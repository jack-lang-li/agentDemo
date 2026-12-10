package com.example.agent.business.security.session;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lettuce.core.RedisCommandTimeoutException;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证会话存储异常过滤器：Redis 故障转 503 且不泄露内部信息，MySQL/业务异常和已提交响应原样传播。
 */
class SessionStorageExceptionFilterTest {

    private final ObjectMapper objectMapper = new ObjectMapper()
            .addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class);
    private final SessionStorageExceptionFilter filter =
            new SessionStorageExceptionFilter(objectMapper);

    @Test
    void shouldReturn503ProblemDetailWhenRedisConnectionFailsWithoutLeakingDetails() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/auth/me");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
            throw new RedisConnectionFailureException("Unable to connect to 10.0.0.88:6379");
        });

        assert503WithoutLeak(response, "10.0.0.88:6379");
    }

    @Test
    void shouldReturn503WhenNestedLettuceExceptionOccursInsideServletException() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/chat/chat");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
            throw new ServletException(
                    "session load failed",
                    new RedisCommandTimeoutException("secret-redis-host:6379 timed out")
            );
        });

        assert503WithoutLeak(response, "secret-redis-host:6379");
    }

    @Test
    void shouldPropagateNonRedisDataAccessAndBusinessExceptions() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/login");
        MockHttpServletResponse response = new MockHttpServletResponse();
        DataAccessResourceFailureException mysqlFailure =
                new DataAccessResourceFailureException("mysql down");

        assertThatThrownBy(() -> filter.doFilter(request, response, (req, res) -> {
            throw mysqlFailure;
        })).isSameAs(mysqlFailure);

        IllegalStateException businessFailure = new IllegalStateException("business error");
        assertThatThrownBy(() -> filter.doFilter(request, response, (req, res) -> {
            throw businessFailure;
        })).isSameAs(businessFailure);
    }

    @Test
    void shouldPropagateRedisExceptionWhenResponseAlreadyCommitted() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/chat/chat");
        MockHttpServletResponse response = new MockHttpServletResponse();
        RedisConnectionFailureException redisFailure =
                new RedisConnectionFailureException("redis lost mid-stream");

        assertThatThrownBy(() -> filter.doFilter(request, response, (req, res) -> {
            response.setStatus(200);
            res.getWriter().write("event: delta\ndata: {}\n\n");
            res.flushBuffer();
            throw redisFailure;
        })).isSameAs(redisFailure);
    }

    private void assert503WithoutLeak(MockHttpServletResponse response, String secretText) throws Exception {
        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getContentType()).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");

        String rawBody = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(rawBody).doesNotContain(secretText);

        JsonNode body = objectMapper.readTree(rawBody);
        assertThat(body.path("code").asText()).isEqualTo("SESSION_SERVICE_UNAVAILABLE");
        assertThat(body.path("detail").asText()).isEqualTo("会话服务暂时不可用，请稍后重试");
    }
}
