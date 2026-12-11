package com.example.agent.llm.client.config;

import com.example.agent.llm.api.ModelClient;
import com.example.agent.llm.client.RemoteModelClient;
import com.example.agent.llm.client.RemoteModelStreamReader;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * llm-client 唯一的 Spring 装配入口，由业务服务显式 @Import 导入。
 *
 * <p>同步与流式使用独立 RestClient 实例，流式客户端严禁包装缓冲工厂或全量正文拦截器。</p>
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(LlmClientProperties.class)
public class LlmClientConfiguration {

    @Bean
    public RestClient llmBlockingRestClient(LlmClientProperties properties) {
        properties.validate();
        return RestClient.builder()
                .requestFactory(createRequestFactory(properties))
                .build();
    }

    @Bean
    public RestClient llmStreamRestClient(LlmClientProperties properties) {
        properties.validate();
        return RestClient.builder()
                .requestFactory(createRequestFactory(properties))
                .build();
    }

    @Bean
    public RemoteModelStreamReader remoteModelStreamReader(ObjectMapper objectMapper) {
        return new RemoteModelStreamReader(objectMapper);
    }

    @Bean
    public ModelClient remoteModelClient(
            LlmClientProperties properties,
            @Qualifier("llmBlockingRestClient") RestClient blockingRestClient,
            @Qualifier("llmStreamRestClient") RestClient streamRestClient,
            RemoteModelStreamReader streamReader,
            ObjectMapper objectMapper) {
        properties.validate();
        return new RemoteModelClient(
                properties,
                blockingRestClient,
                streamRestClient,
                streamReader,
                objectMapper
        );
    }

    private SimpleClientHttpRequestFactory createRequestFactory(LlmClientProperties properties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(properties.getConnectTimeoutMillis());
        factory.setReadTimeout(properties.getReadTimeoutMillis());
        return factory;
    }
}