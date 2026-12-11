package com.example.agent.llm.service.security;

import com.example.agent.llm.api.protocol.LlmInternalProtocol;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证内部令牌过滤器的缺失、错误、空白与合法场景。
 */
class InternalTokenFilterTest {

    private ObjectMapper objectMapper;
    private InternalTokenFilter filter;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        objectMapper.addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class);
        filter = new InternalTokenFilter("secret-token-123", objectMapper);
    }

    @Test
    void shouldRejectMissingTokenWithProblemDetail() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", LlmInternalProtocol.PATH_GENERATE);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean invoked = new AtomicBoolean(false);

        filter.doFilter(request, response, (req, res) -> invoked.set(true));

        assertThat(invoked.get()).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(response.getContentType()).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);

        JsonNode body = objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
        assertThat(body.path("code").asText()).isEqualTo(LlmInternalProtocol.ERROR_CODE_UNAUTHORIZED);
        assertThat(body.path("detail").asText()).isEqualTo("内部服务认证失败");
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).doesNotContain("secret-token-123");
    }

    @Test
    void shouldRejectWrongOrBlankToken() throws Exception {
        for (String badToken : new String[]{"", "   ", "wrong-token", "secret-token-124"}) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", LlmInternalProtocol.PATH_GENERATE_STREAM);
            request.addHeader(LlmInternalProtocol.HEADER_INTERNAL_TOKEN, badToken);
            MockHttpServletResponse response = new MockHttpServletResponse();
            AtomicBoolean invoked = new AtomicBoolean(false);

            filter.doFilter(request, response, (req, res) -> invoked.set(true));

            assertThat(invoked.get()).isFalse();
            assertThat(response.getStatus()).isEqualTo(401);
        }
    }

    @Test
    void shouldAllowRequestWhenTokenMatchesExactly() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", LlmInternalProtocol.PATH_GENERATE);
        request.addHeader(LlmInternalProtocol.HEADER_INTERNAL_TOKEN, "secret-token-123");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(chain.getRequest()).isSameAs(request);
    }
}
