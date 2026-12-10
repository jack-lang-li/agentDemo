package com.example.agent.business.security.session;

import com.example.agent.business.identity.security.AuthenticatedUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.MapSession;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证租户用户会话索引解析、索引键校验及会话策略属性校验。
 */
class TenantUserIndexResolverTest {

    private final TenantUserIndexResolver resolver = new TenantUserIndexResolver();

    @Test
    void shouldResolveTenantAndInternalUserIdIndexInsteadOfUsername() {
        AuthenticatedUser user = new AuthenticatedUser(
                "tenant-a", "user-101", "alice", "$2a$10$hash",
                List.of("chat:agent:invoke", "order:query"), true
        );
        UsernamePasswordAuthenticationToken auth =
                UsernamePasswordAuthenticationToken.authenticated(user, null, user.getAuthorities());

        MapSession session = new MapSession();
        session.setAttribute(
                HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
                new SecurityContextImpl(auth)
        );

        Map<String, String> indexes = resolver.resolveIndexesFor(session);

        assertThat(indexes).containsExactlyEntriesOf(Map.of(
                FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME,
                "tenant-a:user-101"
        ));
    }

    @Test
    void shouldKeepSameUsernameInDifferentTenantsDistinct() {
        AuthenticatedUser tenantAAlice = new AuthenticatedUser(
                "tenant-a", "u-1", "alice", "$2a$10$hash", List.of("order:query"), true
        );
        AuthenticatedUser tenantBAlice = new AuthenticatedUser(
                "tenant-b", "u-1", "alice", "$2a$10$hash", List.of("order:query"), true
        );

        MapSession sessionA = sessionWithUser(tenantAAlice);
        MapSession sessionB = sessionWithUser(tenantBAlice);

        String keyA = resolver.resolveIndexesFor(sessionA)
                .get(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME);
        String keyB = resolver.resolveIndexesFor(sessionB)
                .get(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME);

        assertThat(keyA).isEqualTo("tenant-a:u-1");
        assertThat(keyB).isEqualTo("tenant-b:u-1");
        assertThat(keyA).isNotEqualTo(keyB);
    }

    @Test
    void shouldReturnEmptyIndexesForNullAnonymousOrUnsupportedSession() {
        assertThat(resolver.resolveIndexesFor(null)).isEmpty();
        assertThat(resolver.resolveIndexesFor(new MapSession())).isEmpty();

        MapSession anonymousSession = new MapSession();
        AnonymousAuthenticationToken anon = new AnonymousAuthenticationToken(
                "key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")
        );
        anonymousSession.setAttribute(
                HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
                new SecurityContextImpl(anon)
        );
        assertThat(resolver.resolveIndexesFor(anonymousSession)).isEmpty();

        MapSession unsupportedSession = new MapSession();
        UsernamePasswordAuthenticationToken plainAuth = UsernamePasswordAuthenticationToken.authenticated(
                "plain-user", null, AuthorityUtils.createAuthorityList("order:query")
        );
        unsupportedSession.setAttribute(
                HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
                new SecurityContextImpl(plainAuth)
        );
        assertThat(resolver.resolveIndexesFor(unsupportedSession)).isEmpty();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", " user-1", "user-1 "})
    void shouldRejectInvalidPrincipalKeyArguments(String invalidUserId) {
        assertThatThrownBy(() -> SessionPrincipalKey.of("tenant-a", invalidUserId))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SessionPrincipalKey.of("bad:tenant", "user-1"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldValidateSessionMaxLifetimeProperty() {
        SessionSecurityProperties properties = new SessionSecurityProperties();
        assertThat(properties.getMaxLifetime()).isEqualTo(Duration.ofHours(12));

        properties.setMaxLifetime(Duration.ofMinutes(30));
        assertThat(properties.getMaxLifetime()).isEqualTo(Duration.ofMinutes(30));

        assertThatThrownBy(() -> properties.setMaxLifetime(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setMaxLifetime(Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setMaxLifetime(Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static MapSession sessionWithUser(AuthenticatedUser user) {
        UsernamePasswordAuthenticationToken auth =
                UsernamePasswordAuthenticationToken.authenticated(user, null, user.getAuthorities());
        MapSession session = new MapSession();
        session.setAttribute(
                HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
                new SecurityContextImpl(auth)
        );
        return session;
    }
}
