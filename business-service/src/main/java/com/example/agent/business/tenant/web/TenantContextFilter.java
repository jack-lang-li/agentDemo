package com.example.agent.business.tenant.web;

import com.example.agent.business.identity.security.AuthenticatedUser;
import com.example.agent.business.tenant.context.TenantContext;
import com.example.agent.business.tenant.context.TenantScope;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Objects;

/**
 * 在 HTTP 请求处理期间建立租户作用域。
 *
 * 仅加入 SecurityFilterChain。
 */
public final class TenantContextFilter
        extends OncePerRequestFilter {

    private final LoginTenantResolver loginTenantResolver;

    public TenantContextFilter(
            LoginTenantResolver loginTenantResolver) {

        this.loginTenantResolver =
                Objects.requireNonNull(loginTenantResolver);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain chain)
            throws ServletException, IOException {

        if (TenantContext.currentTenantIdOrNull() != null) {
            throw new IllegalStateException(
                    "HTTP 入口不应残留租户作用域"
            );
        }

        String tenantId = resolveTenant(request);

        if (tenantId == null) {
            // 公共入口可以没有租户；
            // 如果访问租户表，SQL 插件会明确拒绝。
            chain.doFilter(request, response);
            return;
        }

        try (TenantScope ignored =
                     TenantScope.open(tenantId)) {
            chain.doFilter(request, response);
        }
    }

    private String resolveTenant(
            HttpServletRequest request) {

        Authentication authentication =
                SecurityContextHolder.getContext()
                        .getAuthentication();

        if (authentication != null
                && authentication.isAuthenticated()
                && !(authentication
                instanceof AnonymousAuthenticationToken)) {

            if (!(authentication.getPrincipal()
                    instanceof AuthenticatedUser user)) {
                throw new IllegalStateException(
                        "不支持的认证主体类型"
                );
            }

            return user.callerContext().tenantId();
        }

        boolean login =
                "POST".equals(request.getMethod())
                        && (request.getContextPath()
                        + "/api/auth/login")
                        .equals(request.getRequestURI());

        return login
                ? loginTenantResolver.resolve(request)
                : null;
    }
}