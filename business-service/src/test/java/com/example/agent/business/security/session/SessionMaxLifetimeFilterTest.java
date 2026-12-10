package com.example.agent.business.security.session;

import com.example.agent.business.identity.security.AuthenticatedUser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证绝对最长登录时限过滤器的放行、超期销毁、401 响应及公开入口透传行为。
 */
class SessionMaxLifetimeFilterTest {

    private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");

    private final ObjectMapper objectMapper = new ObjectMapper()
            .addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class);
    private final SessionSecurityProperties properties = createProperties(Duration.ofHours(12));
    private final SessionMaxLifetimeFilter filter =
            new SessionMaxLifetimeFilter(properties, Clock.fixed(NOW, ZoneOffset.UTC), objectMapper);

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void shouldPassThroughWhenSessionIsWithinMaxLifetime() throws Exception {
        authenticateAlice();
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(
                SessionAttributes.AUTH_ESTABLISHED_AT,
                NOW.minus(Duration.ofHours(11)).toEpochMilli()
        );
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/auth/me");
        request.setSession(session);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean downstreamCalled = new AtomicBoolean(false);

        filter.doFilter(request, response, (req, res) -> downstreamCalled.set(true));

        assertThat(downstreamCalled.get()).isTrue();
        assertThat(session.isInvalid()).isFalse();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
    }

    @Test
    void shouldInvalidateSessionAndReturn401WhenProtectedRequestExceedsMaxLifetime() throws Exception {
        authenticateAlice();
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(
                SessionAttributes.AUTH_ESTABLISHED_AT,
                NOW.minus(Duration.ofHours(12)).toEpochMilli()
        );
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/chat/chat");
        request.setSession(session);
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain failIfCalled = (req, res) -> {
            throw new AssertionError("超期受保护请求不应继续进入下游过滤器");
        };

        filter.doFilter(request, response, failIfCalled);

        assertThat(session.isInvalid()).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentType()).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");

        JsonNode body = objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
        assertThat(body.path("code").asText()).isEqualTo("UNAUTHENTICATED");
        assertThat(body.path("detail").asText()).isEqualTo("请先登录");
    }

    @ParameterizedTest
    @CsvSource({
            "GET,/api/auth/csrf",
            "GET,/actuator/health",
            "POST,/api/auth/login",
            "POST,/api/auth/logout"
    })
    void shouldInvalidateExpiredSessionAndAllowPublicOrAuthEndpointsToContinue(
            String method, String path) throws Exception {

        authenticateAlice();
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(
                SessionAttributes.AUTH_ESTABLISHED_AT,
                NOW.minus(Duration.ofHours(13)).toEpochMilli()
        );
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/ctx" + path);
        request.setContextPath("/ctx");
        request.setSession(session);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean downstreamCalled = new AtomicBoolean(false);

        filter.doFilter(request, response, (req, res) -> {
            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
            downstreamCalled.set(true);
        });

        assertThat(session.isInvalid()).isTrue();
        assertThat(downstreamCalled.get()).isTrue();
    }

    @Test
    void shouldRejectCorruptedTimestampAttributeAsExpired() throws Exception {
        authenticateAlice();
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SessionAttributes.AUTH_ESTABLISHED_AT, "not-a-timestamp");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/auth/me");
        request.setSession(session);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
            throw new AssertionError("异常时间戳属性应按已过期拦截");
        });

        assertThat(session.isInvalid()).isTrue();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    void shouldIgnoreUnauthenticatedAndAnonymousRequests() throws Exception {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(
                SessionAttributes.AUTH_ESTABLISHED_AT,
                NOW.minus(Duration.ofDays(3)).toEpochMilli()
        );
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                "anon", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")
        ));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/auth/csrf");
        request.setSession(session);
        AtomicBoolean downstreamCalled = new AtomicBoolean(false);

        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> downstreamCalled.set(true));

        assertThat(downstreamCalled.get()).isTrue();
        assertThat(session.isInvalid()).isFalse();
    }

    private static SessionSecurityProperties createProperties(Duration maxLifetime) {
        SessionSecurityProperties properties = new SessionSecurityProperties();
        properties.setMaxLifetime(maxLifetime);
        return properties;
    }

    private static void authenticateAlice() {
        AuthenticatedUser alice = new AuthenticatedUser(
                "tenant-a", "u-1", "alice", "$2a$10$hash", List.of("chat:agent:invoke"), true
        );
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(alice, null, alice.getAuthorities())
        );
    }
}
