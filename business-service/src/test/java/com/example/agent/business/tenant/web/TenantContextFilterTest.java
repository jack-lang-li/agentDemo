package com.example.agent.business.tenant.web;

import com.example.agent.business.identity.security.AuthenticatedUser;
import com.example.agent.business.tenant.context.TenantContext;
import com.example.agent.business.tenant.context.TenantScope;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 验证 HTTP 入口租户解析、匿名放行、异常清理以及非法主体与遗留上下文拒绝。 */
class TenantContextFilterTest {

    private final ConfiguredLoginTenantResolver resolver =
            new ConfiguredLoginTenantResolver("deploy-tenant-1");
    private final TenantContextFilter filter = new TenantContextFilter(resolver);

    @AfterEach
    void clearContexts() {
        SecurityContextHolder.clearContext();
        assertThat(TenantContext.currentTenantIdOrNull()).isNull();
    }

    @Test
    void shouldResolveConfiguredTenantAndIgnoreUntrustedRequestHeadersAndParams() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/login");
        request.addHeader("X-Tenant-Id", "forged-tenant");
        request.setParameter("tenantId", "forged-tenant");

        assertThat(resolver.resolve(request)).isEqualTo("deploy-tenant-1");
        assertThatThrownBy(() -> new ConfiguredLoginTenantResolver("invalid tenant"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldBindAuthenticatedUserTenantAndCleanUpAfterDownstreamFailure() throws Exception {
        AuthenticatedUser principal = new AuthenticatedUser(
                "user-tenant-1", "u-1", "alice", "$2a$10$hash", List.of("order:query"), true);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/chat/chat");
        request.addHeader("X-Tenant-Id", "forged-tenant");
        AtomicReference<String> seenTenant = new AtomicReference<>();

        assertThatThrownBy(() -> filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
            seenTenant.set(TenantContext.requireTenantId());
            throw new RuntimeException("downstream-error");
        })).hasMessage("downstream-error");

        assertThat(seenTenant.get()).isEqualTo("user-tenant-1");
        assertThat(TenantContext.currentTenantIdOrNull()).isNull();
    }

    @Test
    void shouldBindConfiguredTenantForUnauthenticatedLoginPostIncludingContextPath() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                "anon", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/ctx/api/auth/login");
        request.setContextPath("/ctx");
        request.addHeader("X-Tenant-Id", "forged-tenant");
        AtomicReference<String> seenTenant = new AtomicReference<>();

        filter.doFilter(request, new MockHttpServletResponse(), (req, res) ->
                seenTenant.set(TenantContext.requireTenantId()));

        assertThat(seenTenant.get()).isEqualTo("deploy-tenant-1");
        assertThat(TenantContext.currentTenantIdOrNull()).isNull();
    }

    @Test
    void shouldLeaveNonLoginAnonymousRequestsWithoutTenantScope() throws Exception {
        for (String[] pair : new String[][]{
                {"GET", "/api/auth/csrf"},
                {"GET", "/actuator/health"},
                {"GET", "/api/auth/login"},
                {"POST", "/api/chat/chat"}
        }) {
            MockHttpServletRequest request = new MockHttpServletRequest(pair[0], pair[1]);
            AtomicReference<String> seenTenant = new AtomicReference<>("unset");
            filter.doFilter(request, new MockHttpServletResponse(), (req, res) ->
                    seenTenant.set(TenantContext.currentTenantIdOrNull()));
            assertThat(seenTenant.get()).as("%s %s", pair[0], pair[1]).isNull();
        }
    }

    @Test
    void shouldRejectUnsupportedAuthenticatedPrincipal() {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        "plain-string-principal", null, AuthorityUtils.createAuthorityList("order:query")));

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/auth/me");
        FilterChain chain = (req, res) -> {
            throw new AssertionError("不应继续执行过滤器链");
        };

        assertThatThrownBy(() -> filter.doFilter(request, new MockHttpServletResponse(), chain))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void shouldRejectRequestWhenLeakedTenantScopeAlreadyExistsAtEntry() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/health");
        FilterChain chain = (req, res) -> {
            throw new AssertionError("存在遗留租户时不应继续执行过滤器链");
        };

        try (TenantScope ignored = TenantScope.open("leaked-tenant")) {
            assertThatThrownBy(() -> filter.doFilter(request, new MockHttpServletResponse(), chain))
                    .isInstanceOf(IllegalStateException.class);
        }
    }
}
