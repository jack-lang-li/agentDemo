package com.example.agent.business.security.session;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lettuce.core.RedisException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * 会话存储（Redis）异常兜底过滤器。
 *
 * 位于 SessionRepositoryFilter 之前：Redis 不可用时统一返回 503 ProblemDetail，
 * 不暴露内部连接信息，也不包装响应体（保证 SSE 无正文缓冲）。
 */
public final class SessionStorageExceptionFilter extends OncePerRequestFilter {

    private static final Logger logger =
            LoggerFactory.getLogger(SessionStorageExceptionFilter.class);

    private static final int MAX_CAUSE_DEPTH = 10;

    private final ObjectMapper objectMapper;

    public SessionStorageExceptionFilter(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper 不能为空");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {

        try {
            chain.doFilter(request, response);
        } catch (RuntimeException | ServletException exception) {
            if (!isRedisStorageFailure(exception) || response.isCommitted()) {
                throw exception;
            }

            logger.error("会话存储访问失败", exception);
            writeServiceUnavailable(response);
        }
    }

    /** 沿异常链精准识别 Redis 故障，避免误拦截 MySQL 或业务异常。 */
    private boolean isRedisStorageFailure(Throwable throwable) {
        Throwable current = throwable;

        for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH; depth++) {
            if (current instanceof RedisException) {
                return true;
            }

            String className = current.getClass().getName();
            if (className.startsWith("org.springframework.data.redis.")
                    || className.startsWith("io.lettuce.core.")) {
                return true;
            }

            current = current.getCause();
        }

        return false;
    }

    private void writeServiceUnavailable(HttpServletResponse response) throws IOException {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatusCode.valueOf(503),
                "会话服务暂时不可用，请稍后重试"
        );
        problem.setProperty("code", "SESSION_SERVICE_UNAVAILABLE");

        response.setStatus(503);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setHeader("Cache-Control", "no-store");

        objectMapper.writeValue(response.getOutputStream(), problem);
    }
}