package com.example.agent.business.tenant.context;

import java.util.regex.Pattern;

/**
 * 数据库访问期间的当前租户。
 * 只能通过 TenantScope 建立和关闭作用域。
 */
public final class TenantContext {

    private static final Pattern TENANT_ID =
            Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private static final ThreadLocal<TenantScope> CURRENT =
            new ThreadLocal<>();

    private TenantContext() {
    }

    public static String currentTenantIdOrNull() {
        TenantScope scope = CURRENT.get();
        return scope == null ? null : scope.tenantId();
    }

    public static String requireTenantId() {
        String tenantId = currentTenantIdOrNull();

        if (tenantId == null) {
            throw new IllegalStateException(
                    "当前执行缺少租户作用域"
            );
        }

        return tenantId;
    }

    public static void requireTenant(String expectedTenantId) {
        if (!requireTenantId().equals(
                validateTenantId(expectedTenantId))) {
            throw new IllegalStateException(
                    "调用者与当前租户作用域不一致"
            );
        }
    }

    public static String validateTenantId(String tenantId) {
        if (tenantId == null
                || !TENANT_ID.matcher(tenantId).matches()) {
            throw new IllegalArgumentException(
                    "tenantId 必须为 1 至 64 位字母、数字、下划线或连字符"
            );
        }

        return tenantId;
    }

    static TenantScope currentScope() {
        return CURRENT.get();
    }

    static void restore(TenantScope scope) {
        if (scope == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(scope);
        }
    }
}