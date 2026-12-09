package com.example.agent.business.tenant.context;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 租户作用域与上下文不变量验证。 */
class TenantContextTest {

    @AfterEach
    void verifyNoResidualTenantScope() {
        assertThat(TenantContext.currentTenantIdOrNull()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"a", "tenant_1-A", "1234567890123456789012345678901234567890123456789012345678901234"})
    void shouldAcceptValidTenantIdentifiers(String tenantId) {
        assertThat(TenantContext.validateTenantId(tenantId)).isEqualTo(tenantId);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            " ",
            " tenant-a",
            "tenant-a ",
            "tenant.a",
            "tenant'a",
            "tenant/a",
            "租户1",
            "12345678901234567890123456789012345678901234567890123456789012345"
    })
    void shouldRejectInvalidTenantIdentifiers(String invalidTenantId) {
        assertThatThrownBy(() -> TenantContext.validateTenantId(invalidTenantId))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TenantScope.open(invalidTenantId))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRequireActiveAndMatchingTenantScope() {
        assertThat(TenantContext.currentTenantIdOrNull()).isNull();
        assertThatThrownBy(TenantContext::requireTenantId)
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> TenantContext.requireTenant("tenant-a"))
                .isInstanceOf(IllegalStateException.class);

        try (TenantScope ignored = TenantScope.open("tenant-a")) {
            assertThat(TenantContext.currentTenantIdOrNull()).isEqualTo("tenant-a");
            assertThat(TenantContext.requireTenantId()).isEqualTo("tenant-a");
            TenantContext.requireTenant("tenant-a");

            assertThatThrownBy(() -> TenantContext.requireTenant("tenant-b"))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> TenantContext.requireTenant("bad tenant"))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        assertThat(TenantContext.currentTenantIdOrNull()).isNull();
    }

    @Test
    void shouldAllowSameTenantNestingAndRestoreOuterScopeOnClose() {
        try (TenantScope outer = TenantScope.open("tenant-a")) {
            try (TenantScope inner = TenantScope.open("tenant-a")) {
                assertThat(TenantContext.requireTenantId()).isEqualTo("tenant-a");
            }
            assertThat(TenantContext.requireTenantId()).isEqualTo("tenant-a");
        }
        assertThat(TenantContext.currentTenantIdOrNull()).isNull();
    }

    @Test
    void shouldRejectSwitchingTenantInsideActiveScope() {
        try (TenantScope ignored = TenantScope.open("tenant-a")) {
            assertThatThrownBy(() -> TenantScope.open("tenant-b"))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(TenantContext.requireTenantId()).isEqualTo("tenant-a");
        }
    }

    @Test
    void shouldRejectOutOfOrderClosingAndStillAllowProperCleanup() {
        TenantScope outer = TenantScope.open("tenant-a");
        TenantScope inner = TenantScope.open("tenant-a");
        try {
            assertThatThrownBy(outer::close)
                    .isInstanceOf(IllegalStateException.class);
            assertThat(TenantContext.requireTenantId()).isEqualTo("tenant-a");
        } finally {
            inner.close();
            outer.close();
        }
        // 已关闭的作用域重复关闭保持幂等。
        outer.close();
    }

    @Test
    void shouldRejectClosingScopeFromDifferentThread() {
        try (TenantScope scope = TenantScope.open("tenant-a")) {
            CompletableFuture<Void> crossThreadClose = CompletableFuture.runAsync(scope::close);
            assertThatThrownBy(crossThreadClose::get)
                    .isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(IllegalStateException.class);
            assertThat(TenantContext.requireTenantId()).isEqualTo("tenant-a");
        }
    }

    @Test
    void shouldCleanUpScopeWhenBlockThrows() {
        assertThatThrownBy(() -> {
            try (TenantScope ignored = TenantScope.open("tenant-a")) {
                assertThat(TenantContext.requireTenantId()).isEqualTo("tenant-a");
                throw new RuntimeException("boom");
            }
        }).hasMessage("boom");

        assertThat(TenantContext.currentTenantIdOrNull()).isNull();
    }
}
