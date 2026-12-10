package com.example.agent.business.security.session;

import com.example.agent.business.identity.adapter.persistence.mapper.LocalAccountMapper;
import com.example.agent.business.identity.security.AuthenticatedUser;
import com.example.agent.business.tenant.context.TenantScope;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.IndexResolver;
import org.springframework.session.MapSession;
import org.springframework.session.Session;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 验证集中会话撤销：全端踢下线、跨租户同名隔离、按角色批量撤销与租户作用域强校验。
 */
class SessionRevocationServiceTest {

    private final InMemoryIndexedSessionRepository sessionRepository =
            new InMemoryIndexedSessionRepository(new TenantUserIndexResolver());
    private final LocalAccountMapper accountMapper = mock(LocalAccountMapper.class);
    private final SessionRevocationService service =
            new SessionRevocationService(sessionRepository, accountMapper);

    @Test
    void shouldRevokeAllDevicesForTargetUserWithoutAffectingOtherUsersOrOtherTenants() {
        String aliceDesktop = saveAuthenticatedSession("tenant-a", "user-1", "alice");
        String aliceMobile = saveAuthenticatedSession("tenant-a", "user-1", "alice");
        String bobSession = saveAuthenticatedSession("tenant-a", "user-2", "bob");
        String otherTenantSameId = saveAuthenticatedSession("tenant-b", "user-1", "alice");

        int revoked = service.revokeByUser("tenant-a", "user-1");

        assertThat(revoked).isEqualTo(2);
        assertThat(sessionRepository.findById(aliceDesktop)).isNull();
        assertThat(sessionRepository.findById(aliceMobile)).isNull();
        assertThat(sessionRepository.findById(bobSession)).isNotNull();
        assertThat(sessionRepository.findById(otherTenantSameId)).isNotNull();
        assertThat(service.revokeByUser("tenant-a", "user-1")).isZero();
    }

    @Test
    void shouldRevokeAllSessionsOfUsersAssignedToRoleWithinMatchingTenantScope() {
        String alice1 = saveAuthenticatedSession("tenant-a", "user-1", "alice");
        String alice2 = saveAuthenticatedSession("tenant-a", "user-1", "alice");
        String bob1 = saveAuthenticatedSession("tenant-a", "user-2", "bob");
        String untouched = saveAuthenticatedSession("tenant-a", "user-3", "carol");
        String otherTenant = saveAuthenticatedSession("tenant-b", "user-1", "alice");

        when(accountMapper.findUserIdsByRole("role-support"))
                .thenReturn(List.of("user-1", "user-2", "user-without-session"));

        int totalRevoked;
        try (TenantScope ignored = TenantScope.open("tenant-a")) {
            totalRevoked = service.revokeByRole("tenant-a", "role-support");
        }

        assertThat(totalRevoked).isEqualTo(3);
        assertThat(sessionRepository.findById(alice1)).isNull();
        assertThat(sessionRepository.findById(alice2)).isNull();
        assertThat(sessionRepository.findById(bob1)).isNull();
        assertThat(sessionRepository.findById(untouched)).isNotNull();
        assertThat(sessionRepository.findById(otherTenant)).isNotNull();
        verify(accountMapper).findUserIdsByRole("role-support");
    }

    @Test
    void shouldReturnZeroWhenNoUsersAreAssignedToRole() {
        when(accountMapper.findUserIdsByRole("empty-role")).thenReturn(List.of());

        int revoked;
        try (TenantScope ignored = TenantScope.open("tenant-a")) {
            revoked = service.revokeByRole("tenant-a", "empty-role");
        }

        assertThat(revoked).isZero();
        verify(accountMapper).findUserIdsByRole("empty-role");
    }

    @Test
    void shouldRejectRoleRevocationWhenTenantScopeIsMissingOrMismatched() {
        String aliceSession = saveAuthenticatedSession("tenant-a", "user-1", "alice");

        assertThatThrownBy(() -> service.revokeByRole("tenant-a", "role-support"))
                .isInstanceOf(IllegalStateException.class);

        try (TenantScope ignored = TenantScope.open("tenant-b")) {
            assertThatThrownBy(() -> service.revokeByRole("tenant-a", "role-support"))
                    .isInstanceOf(IllegalStateException.class);
        }

        verifyNoInteractions(accountMapper);
        assertThat(sessionRepository.findById(aliceSession)).isNotNull();
    }

    @Test
    void shouldRejectBlankOrInvalidRoleIdBeforeCheckingTenantScope() {
        assertThatThrownBy(() -> service.revokeByRole("tenant-a", " "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.revokeByRole("tenant-a", " role-1"))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(accountMapper);
    }

    private String saveAuthenticatedSession(String tenantId, String userId, String username) {
        AuthenticatedUser user = new AuthenticatedUser(
                tenantId, userId, username, "$2a$10$hash", List.of("chat:agent:invoke"), true
        );
        user.eraseCredentials();
        UsernamePasswordAuthenticationToken auth =
                UsernamePasswordAuthenticationToken.authenticated(user, null, user.getAuthorities());

        MapSession session = sessionRepository.createSession();
        session.setAttribute(
                HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
                new SecurityContextImpl(auth)
        );
        sessionRepository.save(session);
        return session.getId();
    }

    /** 基于真实 IndexResolver 的内存索引会话仓库，用于无外部 Redis 的离线行为验证。 */
    private static final class InMemoryIndexedSessionRepository
            implements FindByIndexNameSessionRepository<MapSession> {

        private final Map<String, MapSession> store = new ConcurrentHashMap<>();
        private final IndexResolver<Session> indexResolver;

        private InMemoryIndexedSessionRepository(IndexResolver<Session> indexResolver) {
            this.indexResolver = indexResolver;
        }

        @Override
        public MapSession createSession() {
            return new MapSession();
        }

        @Override
        public void save(MapSession session) {
            store.put(session.getId(), new MapSession(session));
        }

        @Override
        public MapSession findById(String id) {
            MapSession saved = store.get(id);
            return saved == null ? null : new MapSession(saved);
        }

        @Override
        public void deleteById(String id) {
            store.remove(id);
        }

        @Override
        public Map<String, MapSession> findByIndexNameAndIndexValue(
                String indexName, String indexValue) {

            Map<String, MapSession> matched = new LinkedHashMap<>();
            for (MapSession session : store.values()) {
                Map<String, String> indexes = indexResolver.resolveIndexesFor(session);
                if (indexValue.equals(indexes.get(indexName))) {
                    matched.put(session.getId(), new MapSession(session));
                }
            }
            return matched;
        }
    }
}
