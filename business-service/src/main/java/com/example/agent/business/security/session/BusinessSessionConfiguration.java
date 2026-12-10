package com.example.agent.business.security.session;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.DispatcherType;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.session.IndexResolver;
import org.springframework.session.Session;
import org.springframework.session.web.http.SessionRepositoryFilter;

import java.util.EnumSet;

/**
 * 集中会话（Redis + Spring Session）装配配置。
 */
@Configuration(proxyBeanMethods = false)
public class BusinessSessionConfiguration {

    /**
     * 提供自定义租户用户索引解析器。
     * Spring Session 在 indexed 模式下会自动将其注入 RedisIndexedSessionRepository。
     */
    @Bean
    public IndexResolver<Session> sessionIndexResolver() {
        return new TenantUserIndexResolver();
    }

    /**
     * 将 Redis 会话异常处理过滤器固定在 SessionRepositoryFilter 之前。
     * 仅拦截初次 REQUEST，跳过 ASYNC/ERROR 派发，不干扰 SSE 流式输出。
     */
    @Bean
    public FilterRegistrationBean<SessionStorageExceptionFilter> sessionStorageExceptionFilter(
            ObjectMapper objectMapper) {

        FilterRegistrationBean<SessionStorageExceptionFilter> registration =
                new FilterRegistrationBean<>(new SessionStorageExceptionFilter(objectMapper));
        registration.setOrder(SessionRepositoryFilter.DEFAULT_ORDER - 1);
        registration.addUrlPatterns("/*");
        registration.setDispatcherTypes(EnumSet.of(DispatcherType.REQUEST));
        return registration;
    }
}