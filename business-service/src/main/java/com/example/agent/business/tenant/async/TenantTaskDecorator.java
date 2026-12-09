package com.example.agent.business.tenant.async;

import com.example.agent.business.tenant.context.TenantContext;
import com.example.agent.business.tenant.context.TenantScope;
import org.springframework.core.task.TaskDecorator;
import org.springframework.stereotype.Component;

/**
 * 提交任务时捕获租户，
 * 执行任务时建立作用域，结束后恢复或清理。
 */
@Component
public final class TenantTaskDecorator
        implements TaskDecorator {

    @Override
    public Runnable decorate(Runnable runnable) {
        String capturedTenant =
                TenantContext.currentTenantIdOrNull();

        return () -> {
            if (capturedTenant == null) {
                if (TenantContext.currentTenantIdOrNull()
                        != null) {
                    throw new IllegalStateException(
                            "无租户任务不能继承其他作用域"
                    );
                }

                runnable.run();
                return;
            }

            try (TenantScope ignored =
                         TenantScope.open(capturedTenant)) {
                runnable.run();
            }
        };
    }
}