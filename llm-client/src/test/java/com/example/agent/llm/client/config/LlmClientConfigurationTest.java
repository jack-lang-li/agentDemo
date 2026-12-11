package com.example.agent.llm.client.config;

import com.example.agent.llm.api.ModelClient;
import com.example.agent.llm.client.RemoteModelClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证 LlmClientConfiguration 显式装配与缺少内部令牌时的启动期快失败。
 */
class LlmClientConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
            .withUserConfiguration(LlmClientConfiguration.class);

    @Test
    void shouldRegisterSingleRemoteModelClientAndSeparateRestClients() {
        contextRunner
                .withPropertyValues(
                        "agent.llm.client.base-url=http://localhost:8081",
                        "agent.llm.client.internal-token=test-token-123"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ModelClient.class);
                    assertThat(context.getBean(ModelClient.class)).isInstanceOf(RemoteModelClient.class);

                    RestClient blocking = context.getBean("llmBlockingRestClient", RestClient.class);
                    RestClient streaming = context.getBean("llmStreamRestClient", RestClient.class);
                    assertThat(blocking).isNotSameAs(streaming);
                });
    }

    @Test
    void shouldFailFastWhenInternalTokenIsMissing() {
        contextRunner
                .withPropertyValues("agent.llm.client.base-url=http://localhost:8081")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .rootCause()
                            .isInstanceOf(IllegalStateException.class)
                            .hasMessageContaining("LLM_INTERNAL_TOKEN");
                });
    }
}
