package com.example.agent.business.tenant.async;

import com.example.agent.business.tenant.context.TenantContext;
import com.example.agent.business.tenant.context.TenantScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 验证租户作用域跨线程传播、异常清理、线程复用隔离与同线程嵌套。 */
class TenantTaskDecoratorTest {

    private final TenantTaskDecorator decorator = new TenantTaskDecorator();

    @AfterEach
    void verifyMainThreadClean() {
        assertThat(TenantContext.currentTenantIdOrNull()).isNull();
    }

    @Test
    void shouldPropagateCapturedTenantAcrossThreadsAndCleanUpAfterSuccessAndFailure() throws Exception {
        ExecutorService singleWorker = Executors.newSingleThreadExecutor();
        try {
            Runnable tenantATask;
            try (TenantScope ignored = TenantScope.open("tenant-a")) {
                tenantATask = decorator.decorate(() -> {
                    assertThat(TenantContext.requireTenantId()).isEqualTo("tenant-a");
                    throw new IllegalStateException("task-failure");
                });
            }

            Future<?> failed = singleWorker.submit(tenantATask);
            assertThatThrownBy(failed::get)
                    .isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(IllegalStateException.class);

            // 同一工作线程复用时，前一次异常后必须没有任何残留。
            AtomicReference<String> observedWithoutTenant = new AtomicReference<>("unset");
            singleWorker.submit(decorator.decorate(() ->
                    observedWithoutTenant.set(TenantContext.currentTenantIdOrNull()))).get();
            assertThat(observedWithoutTenant.get()).isNull();

            Runnable tenantBTask;
            AtomicReference<String> observedTenantB = new AtomicReference<>();
            try (TenantScope ignored = TenantScope.open("tenant-b")) {
                tenantBTask = decorator.decorate(() ->
                        observedTenantB.set(TenantContext.requireTenantId()));
            }
            singleWorker.submit(tenantBTask).get();
            assertThat(observedTenantB.get()).isEqualTo("tenant-b");

            // 再次检查工作线程已清空。
            String residual = singleWorker.submit(TenantContext::currentTenantIdOrNull).get();
            assertThat(residual).isNull();
        } finally {
            singleWorker.shutdownNow();
        }
    }

    @Test
    void shouldRejectTenantlessTaskInheritingExistingWorkerTenantScope() {
        Runnable tenantlessTask = decorator.decorate(() -> { });

        try (TenantScope ignored = TenantScope.open("tenant-a")) {
            assertThatThrownBy(tenantlessTask::run)
                    .isInstanceOf(IllegalStateException.class);
            assertThat(TenantContext.requireTenantId()).isEqualTo("tenant-a");
        }
    }

    @Test
    void shouldRestoreOuterScopeWhenDecoratedTaskRunsSynchronouslyOnSameTenantThread() {
        AtomicReference<String> innerObserved = new AtomicReference<>();
        try (TenantScope ignored = TenantScope.open("tenant-a")) {
            Runnable decorated = decorator.decorate(() ->
                    innerObserved.set(TenantContext.requireTenantId()));
            decorated.run();
            assertThat(TenantContext.requireTenantId()).isEqualTo("tenant-a");
        }
        assertThat(innerObserved.get()).isEqualTo("tenant-a");
    }
}
