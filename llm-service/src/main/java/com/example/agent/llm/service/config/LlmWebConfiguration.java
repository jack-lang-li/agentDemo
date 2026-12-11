package com.example.agent.llm.service.config;

import com.example.agent.llm.service.security.InternalTokenFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.DispatcherType;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.servlet.config.annotation.AsyncSupportConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.EnumSet;

/**
 * 模型服务 Web 配置：注册内部令牌过滤器和有界流式异步线程池。
 */
@Configuration
@EnableConfigurationProperties(LlmInternalAuthProperties.class)
public class LlmWebConfiguration implements WebMvcConfigurer {

    /** 仅对 /internal/* 的初始 REQUEST 派发校验内部令牌。 */
    @Bean
    public FilterRegistrationBean<InternalTokenFilter> internalTokenFilter(
            LlmInternalAuthProperties properties,
            ObjectMapper objectMapper) {

        String expectedToken = properties.requireValidToken();
        FilterRegistrationBean<InternalTokenFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new InternalTokenFilter(expectedToken, objectMapper));
        registration.addUrlPatterns("/internal/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        registration.setDispatcherTypes(EnumSet.of(DispatcherType.REQUEST));
        return registration;
    }

    /** 供模型流式 SSE 响应使用的有界异步线程池，避免默认无限创建线程。 */
    @Bean
    public ThreadPoolTaskExecutor llmStreamExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(8);
        executor.setMaxPoolSize(16);
        executor.setQueueCapacity(64);
        executor.setThreadNamePrefix("llm-stream-");
        return executor;
    }

    @Override
    public void configureAsyncSupport(AsyncSupportConfigurer configurer) {
        configurer.setTaskExecutor(llmStreamExecutor());
        // 整个流式模型请求的异步超时：5 分钟。
        configurer.setDefaultTimeout(300_000L);
    }
}