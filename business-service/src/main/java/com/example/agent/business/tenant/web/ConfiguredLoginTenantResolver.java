package com.example.agent.business.tenant.web;

import com.example.agent.business.tenant.context.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 当前登录实现仍从服务端部署配置确定租户。
 */
@Component
public class ConfiguredLoginTenantResolver
        implements LoginTenantResolver {

    private final String tenantId;

    public ConfiguredLoginTenantResolver(
            @Value("${app.security.tenant-id}")
            String tenantId) {

        this.tenantId =
                TenantContext.validateTenantId(tenantId);
    }

    @Override
    public String resolve(HttpServletRequest request) {
        return tenantId;
    }
}