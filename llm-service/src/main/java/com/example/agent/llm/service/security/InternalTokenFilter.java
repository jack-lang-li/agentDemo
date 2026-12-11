package com.example.agent.llm.service.security;

import com.example.agent.llm.api.protocol.LlmInternalProtocol;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Objects;

/**
 * 内部模型接口令牌校验过滤器。
 *
 * <p>仅通过 FilterRegistrationBean 挂载到 /internal/*，不标注 @Component，
 * 避免全局注册误拦截 /actuator/health。</p>
 */
public class InternalTokenFilter extends OncePerRequestFilter {

    private static final Logger logger = LoggerFactory.getLogger(InternalTokenFilter.class);

    private final byte[] expectedTokenBytes;
    private final ObjectMapper objectMapper;

    public InternalTokenFilter(String expectedToken, ObjectMapper objectMapper) {
        if (expectedToken == null || expectedToken.isBlank()) {
            throw new IllegalArgumentException("expectedToken 不能为空");
        }
        this.expectedTokenBytes = expectedToken.getBytes(StandardCharsets.UTF_8);
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper 不能为空");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        String actualToken = request.getHeader(LlmInternalProtocol.HEADER_INTERNAL_TOKEN);
        if (!matchesToken(actualToken)) {
            logger.warn("拒绝未授权的内部模型请求：method={}, path={}",
                    request.getMethod(), request.getRequestURI());
            writeUnauthorized(response);
            return;
        }
        filterChain.doFilter(request, response);
    }

    /** 使用常量时间比对校验令牌，避免时序侧信道泄露。 */
    private boolean matchesToken(String actualToken) {
        if (actualToken == null || actualToken.isBlank()) {
            return false;
        }
        byte[] actualBytes = actualToken.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expectedTokenBytes, actualBytes);
    }

    private void writeUnauthorized(HttpServletResponse response) throws IOException {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.UNAUTHORIZED,
                "内部服务认证失败"
        );
        problem.setProperty("code", LlmInternalProtocol.ERROR_CODE_UNAUTHORIZED);

        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), problem);
    }
}