package com.example.agent.llm.service;

import com.example.agent.llm.api.ModelClient;
import com.example.agent.llm.api.protocol.LlmInternalProtocol;
import com.example.agent.llm.provider.responses.ResponsesModelClient;
import com.example.agent.llm.service.security.InternalTokenFilter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.Arrays;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 使用真实独立启动配置及本机 HTTP，不访问任何模型或业务平台。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "agent.model.api-key=test-key",
        "agent.model.base-url=http://model.invalid",
        "app.internal-auth.token=test-internal-token",
        "logging.file.name=target/test-logs/llm-service.log"
})
class LlmServiceWiringTest {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private TestRestTemplate http;

    @Test
    void shouldAssembleModelAndInternalWebBeansWithoutBusinessBeans() {
        assertThat(context.getBeansOfType(ModelClient.class)).hasSize(1);
        assertThat(context.getBean(ModelClient.class)).isInstanceOf(ResponsesModelClient.class);
        assertThat(context.getBeansOfType(InternalTokenFilter.class)).isEmpty();

        FilterRegistrationBean<?> registration = context.getBean(
                "internalTokenFilter", FilterRegistrationBean.class
        );
        assertThat(registration.getFilter()).isInstanceOf(InternalTokenFilter.class);
        assertThat(registration.getUrlPatterns()).containsExactly("/internal/*");
        assertThat(registration.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE);
        assertThat(context.getBean("llmStreamExecutor", ThreadPoolTaskExecutor.class)).isNotNull();

        assertThat(Arrays.stream(context.getBeanDefinitionNames())
                .map(context::getType)
                .filter(type -> type != null)
                .map(Class::getName))
                .noneMatch(name -> name.startsWith("com.example.agent.business."));
    }

    @Test
    void shouldServeHealthProtectInternalEndpointsAndKeepUnknownRoutes404() {
        var health = http.getForEntity("/actuator/health", String.class);
        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(health.getBody()).contains("\"status\":\"UP\"");

        assertThat(http.postForEntity("/api/chat/chat", Map.of("message", "你好"), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        var unauthorized = http.postForEntity(
                LlmInternalProtocol.PATH_GENERATE,
                Map.of("message", "你好"),
                String.class
        );
        assertThat(unauthorized.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(unauthorized.getBody()).contains(LlmInternalProtocol.ERROR_CODE_UNAUTHORIZED);
    }
}
