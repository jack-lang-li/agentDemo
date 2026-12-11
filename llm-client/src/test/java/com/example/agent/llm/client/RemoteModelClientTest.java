package com.example.agent.llm.client;

import com.example.agent.llm.api.model.ConversationMessage;
import com.example.agent.llm.api.model.ModelInput;
import com.example.agent.llm.api.model.ModelResult;
import com.example.agent.llm.api.protocol.LlmInternalProtocol;
import com.example.agent.llm.client.config.LlmClientProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * 验证 RemoteModelClient 的同步与流式协议调用、内部令牌透传、ProblemDetail 异常映射及回调断连透传。
 */
class RemoteModelClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private MockRestServiceServer server;
    private RemoteModelClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();

        LlmClientProperties properties = new LlmClientProperties();
        properties.setBaseUrl("http://llm.test/");
        properties.setInternalToken("secret-internal-token");

        RestClient restClient = builder.build();
        client = new RemoteModelClient(
                properties,
                restClient,
                restClient,
                new RemoteModelStreamReader(objectMapper),
                objectMapper
        );
    }

    @AfterEach
    void verifyAllExpectations() {
        server.verify();
    }

    @Test
    void shouldSendSyncGenerateWithInternalTokenAndHistory() {
        server.expect(requestTo("http://llm.test/internal/v1/model/generate"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(LlmInternalProtocol.HEADER_INTERNAL_TOKEN, "secret-internal-token"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.systemPrompt").value("系统提示"))
                .andExpect(jsonPath("$.message").value("当前问题"))
                .andExpect(jsonPath("$.history[0].role").value("user"))
                .andExpect(jsonPath("$.history[0].content").value("历史问题"))
                .andRespond(withSuccess(
                        "{\"text\":\"同步回答\",\"toolCalls\":[],\"outputItems\":[{\"type\":\"message\"}]}",
                        MediaType.APPLICATION_JSON
                ));

        ModelInput input = ModelInput.text("系统提示", "当前问题")
                .withHistory(List.of(ConversationMessage.user("历史问题")));

        ModelResult result = client.generate(input);

        assertThat(result.text()).isEqualTo("同步回答");
        assertThat(result.outputItems()).hasSize(1);
    }

    @Test
    void shouldMapProblemDetailErrorsOnUnauthorizedAndBadGateway() {
        server.expect(requestTo("http://llm.test/internal/v1/model/generate"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED)
                        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                        .body("{\"code\":\"INTERNAL_UNAUTHORIZED\",\"detail\":\"内部服务认证失败\"}"));

        assertThatThrownBy(() -> client.generate(ModelInput.text("测试")))
                .isInstanceOf(RemoteModelCallException.class)
                .hasMessage("内部服务认证失败")
                .satisfies(ex -> {
                    RemoteModelCallException callEx = (RemoteModelCallException) ex;
                    assertThat(callEx.getHttpStatus()).isEqualTo(401);
                    assertThat(callEx.getErrorCode()).isEqualTo(LlmInternalProtocol.ERROR_CODE_UNAUTHORIZED);
                });
    }

    @Test
    void shouldRejectNonEventStreamContentTypeOnStreamEndpoint() {
        server.expect(requestTo("http://llm.test/internal/v1/model/generate/stream"))
                .andRespond(withSuccess("{\"text\":\"不是流\"}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.generateStream(ModelInput.text("测试"), text -> { }))
                .isInstanceOf(RemoteModelCallException.class)
                .hasMessageContaining("text/event-stream");
    }

    @Test
    void shouldPropagateUncheckedIoExceptionFromDeltaCallbackUnwrapped() {
        String sse = "event: delta\n"
                + "data: {\"text\":\"第一段\"}\n\n"
                + "event: completed\n"
                + "data: {\"text\":\"第一段\",\"toolCalls\":[],\"outputItems\":[]}\n\n";

        server.expect(requestTo("http://llm.test/internal/v1/model/generate/stream"))
                .andExpect(header(LlmInternalProtocol.HEADER_INTERNAL_TOKEN, "secret-internal-token"))
                .andRespond(withSuccess(sse, MediaType.TEXT_EVENT_STREAM));

        List<String> seen = new ArrayList<>();
        assertThatThrownBy(() -> client.generateStream(ModelInput.text("断连测试"), text -> {
            seen.add(text);
            throw new UncheckedIOException(new IOException("browser disconnected"));
        }))
                .isInstanceOf(UncheckedIOException.class)
                .hasCauseInstanceOf(IOException.class);
        assertThat(seen).containsExactly("第一段");
    }
}
