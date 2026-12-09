package com.example.agent.business.tenant.context;

/**
 * 租户作用域。
 *
 * 必须在创建线程内，按嵌套顺序关闭。
 * 同一作用域内不允许切换为其他租户。
 */
public final class TenantScope implements AutoCloseable {

    private final String tenantId;
    private final TenantScope previous;
    private final Thread owner;

    private boolean closed;

    private TenantScope(
            String tenantId,
            TenantScope previous) {

        this.tenantId = tenantId;
        this.previous = previous;
        this.owner = Thread.currentThread();
    }

    public static TenantScope open(String tenantId) {
        String checked =
                TenantContext.validateTenantId(tenantId);

        TenantScope previous =
                TenantContext.currentScope();

        if (previous != null
                && !previous.tenantId.equals(checked)) {
            throw new IllegalStateException(
                    "当前作用域内不允许切换租户"
            );
        }

        TenantScope scope =
                new TenantScope(checked, previous);

        TenantContext.restore(scope);
        return scope;
    }

    String tenantId() {
        return tenantId;
    }

    @Override
    public void close() {
        if (owner != Thread.currentThread()) {
            throw new IllegalStateException(
                    "租户作用域必须在创建线程关闭"
            );
        }

        if (closed) {
            return;
        }

        if (TenantContext.currentScope() != this) {
            throw new IllegalStateException(
                    "租户作用域必须按嵌套顺序关闭"
            );
        }

        TenantContext.restore(previous);
        closed = true;
    }
}