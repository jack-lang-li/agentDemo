package com.example.agent.business.security.session;

import com.example.agent.business.identity.security.AuthenticatedUser;
import com.example.agent.common.core.context.CallerContext;
import com.example.agent.common.core.context.CallerType;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.serializer.JdkSerializationRedisSerializer;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.csrf.DefaultCsrfToken;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证写入 Redis 的安全上下文、登录主体、CSRF 令牌和时间戳可完整序列化与恢复，且不残留密码。
 */
class SessionSerializationTest {

    private final JdkSerializationRedisSerializer serializer =
            new JdkSerializationRedisSerializer();

    @Test
    void shouldRoundTripSecurityContextWithAuthenticatedUserThroughRedisSerializer() {
        AuthenticatedUser user = new AuthenticatedUser(
                "tenant-a", "user-1", "alice", "$2a$10$stored-hash",
                List.of("chat:agent:invoke", "order:query"), true
        );
        // 模拟认证成功后的凭证擦除。
        user.eraseCredentials();

        UsernamePasswordAuthenticationToken auth =
                UsernamePasswordAuthenticationToken.authenticated(user, null, user.getAuthorities());
        SecurityContext originalContext = new SecurityContextImpl(auth);

        byte[] serialized = serializer.serialize(originalContext);
        Object restored = serializer.deserialize(serialized);

        assertThat(restored).isInstanceOf(SecurityContext.class);
        SecurityContext restoredContext = (SecurityContext) restored;
        assertThat(restoredContext.getAuthentication()).isNotNull();
        assertThat(restoredContext.getAuthentication().isAuthenticated()).isTrue();
        assertThat(restoredContext.getAuthentication().getPrincipal())
                .isInstanceOf(AuthenticatedUser.class);

        AuthenticatedUser restoredUser =
                (AuthenticatedUser) restoredContext.getAuthentication().getPrincipal();
        assertThat(restoredUser.getUsername()).isEqualTo("alice");
        assertThat(restoredUser.getPassword()).isNull();
        assertThat(restoredUser.isEnabled()).isTrue();
        assertThat(restoredUser.callerContext()).isEqualTo(
                new CallerContext("tenant-a", CallerType.USER, "user-1")
        );

        List<String> authorities = new ArrayList<>();
        for (GrantedAuthority authority : restoredUser.getAuthorities()) {
            authorities.add(authority.getAuthority());
        }
        assertThat(authorities).containsExactlyInAnyOrder("chat:agent:invoke", "order:query");
    }

    @Test
    void shouldRoundTripCsrfTokenAndAuthTimestampThroughRedisSerializer() {
        DefaultCsrfToken csrfToken =
                new DefaultCsrfToken("X-CSRF-TOKEN", "_csrf", "token-value-123");
        Long establishedAt = 1_700_000_000_000L;

        Object restoredToken = serializer.deserialize(serializer.serialize(csrfToken));
        Object restoredTimestamp = serializer.deserialize(serializer.serialize(establishedAt));

        assertThat(restoredToken).isInstanceOf(DefaultCsrfToken.class);
        DefaultCsrfToken token = (DefaultCsrfToken) restoredToken;
        assertThat(token.getHeaderName()).isEqualTo("X-CSRF-TOKEN");
        assertThat(token.getParameterName()).isEqualTo("_csrf");
        assertThat(token.getToken()).isEqualTo("token-value-123");
        assertThat(restoredTimestamp).isEqualTo(establishedAt);
    }
}
