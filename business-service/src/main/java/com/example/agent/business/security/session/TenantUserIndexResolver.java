package com.example.agent.business.security.session;

import com.example.agent.business.identity.security.AuthenticatedUser;
import com.example.agent.common.core.context.CallerContext;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.IndexResolver;
import org.springframework.session.Session;

import java.util.Map;

/**
 * 按“租户 + 内部用户 ID”建立 Spring Session 索引。
 *
 * 替代默认的登录名索引，防止不同租户同名账号互相误踢，也避免改名或接入 SSO 后索引失效。
 */
public final class TenantUserIndexResolver implements IndexResolver<Session> {

    @Override
    public Map<String, String> resolveIndexesFor(Session session) {
        if (session == null) {
            return Map.of();
        }

        Object contextAttribute = session.getAttribute(
                HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY
        );
        if (!(contextAttribute instanceof SecurityContext securityContext)) {
            return Map.of();
        }

        Authentication authentication = securityContext.getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            return Map.of();
        }

        if (!(authentication.getPrincipal() instanceof AuthenticatedUser user)) {
            return Map.of();
        }

        CallerContext caller = user.callerContext();
        String principalKey = SessionPrincipalKey.of(
                caller.tenantId(),
                caller.callerId()
        );

        return Map.of(
                FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME,
                principalKey
        );
    }
}