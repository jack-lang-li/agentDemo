package com.example.agent.business.security.session;

import com.example.agent.business.tenant.context.TenantContext;

/**
 * Redis 会话索引键构造器。
 *
 * 复用租户 ID 白名单校验（字符集不含冒号），确保 "tenantId:userId" 跨租户绝对唯一。
 */
public final class SessionPrincipalKey {

    private SessionPrincipalKey() {
    }

    /** 构造按租户隔离的用户会话索引键。 */
    public static String of(String tenantId, String userId) {
        String validTenantId = TenantContext.validateTenantId(tenantId);

        if (userId == null
                || userId.isBlank()
                || !userId.equals(userId.strip())) {
            throw new IllegalArgumentException(
                    "userId 不能为空或包含首尾空白"
            );
        }

        return validTenantId + ":" + userId;
    }
}