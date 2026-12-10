package com.example.agent.business.security.session;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Objects;

/**
 * 绝对最长登录时限校验过滤器。
 *
 * 位于 SecurityContextHolderFilter 之后、TenantContextFilter 之前：
 * 已认证会话超过最长登录时限时立即失效并清理认证上下文，防止通过高频访问无限续期。
 */
public final class SessionMaxLifetimeFilter extends OncePerRequestFilter {

    private final SessionSecurityProperties properties;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    public SessionMaxLifetimeFilter(
            SessionSecurityProperties properties,
            Clock clock,
            ObjectMapper objectMapper) {

        this.properties = Objects.requireNonNull(properties, "properties 不能为空");
        this.clock = Objects.requireNonNull(clock, "clock 不能为空");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper 不能为空");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {

        if (!isAuthenticated()) {
            chain.doFilter(request, response);
            return;
        }

        HttpSession session = request.getSession(false);
        if (session == null || !isSessionExpired(session)) {
            chain.doFilter(request, response);
            return;
        }

        // 会话超过绝对最长时限：立即销毁会话并清空本次请求认证上下文。
        session.invalidate();
        SecurityContextHolder.clearContext();

        // 公开端点与登录/退出入口允许继续流程，避免用户无法重新登录或获取 CSRF。
        if (shouldPassThrough(request)) {
            chain.doFilter(request, response);
            return;
        }

        writeUnauthenticated(response);
    }

    private boolean isAuthenticated() {
        Authentication authentication =
                SecurityContextHolder.getContext().getAuthentication();

        return authentication != null
                && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken);
    }

    /** 优先以认证建立时间为准，兼容缺属性场景时回退到 Session 创建时间。 */
    private boolean isSessionExpired(HttpSession session) {
        Object attribute = session.getAttribute(SessionAttributes.AUTH_ESTABLISHED_AT);
        long establishedAt;

        if (attribute == null) {
            establishedAt = session.getCreationTime();
        } else if (attribute instanceof Long timestamp) {
            establishedAt = timestamp;
        } else {
            // 属性类型异常时按已过期处理，保守拒绝。
            return true;
        }

        long elapsedMillis = clock.millis() - establishedAt;
        long maxLifetimeMillis = properties.getMaxLifetime().toMillis();
        return elapsedMillis >= maxLifetimeMillis;
    }

    private boolean shouldPassThrough(HttpServletRequest request) {
        String path = request.getRequestURI()
                .substring(request.getContextPath().length());
        String method = request.getMethod();

        if ("GET".equals(method)) {
            return "/api/auth/csrf".equals(path) || "/actuator/health".equals(path);
        }
        if ("POST".equals(method)) {
            return "/api/auth/login".equals(path) || "/api/auth/logout".equals(path);
        }
        return false;
    }

    private void writeUnauthenticated(HttpServletResponse response) throws IOException {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatusCode.valueOf(401),
                "请先登录"
        );
        problem.setProperty("code", "UNAUTHENTICATED");

        response.setStatus(401);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setHeader("Cache-Control", "no-store");

        objectMapper.writeValue(response.getOutputStream(), problem);
    }
}