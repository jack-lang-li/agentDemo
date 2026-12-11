package com.example.agent.llm.service.web;

import com.example.agent.llm.api.ModelClient;
import com.example.agent.llm.api.model.ConversationMessage;
import com.example.agent.llm.api.model.ModelInput;
import com.example.agent.llm.api.model.ModelResult;
import com.example.agent.llm.api.model.ToolCall;
import com.example.agent.llm.api.protocol.LlmInternalProtocol;
import com.example.agent.llm.api.protocol.ModelGenerateRequest;
import com.example.agent.llm.api.protocol.ModelGenerateResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 通过真实内嵌 Tomcat 端口验证内部模型生成接口的鉴权、同步 JSON、400/502 异常和真实流式 SSE 透传。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "agent.model.api-key=test-key",
        "agent.model.base-url=http://model.invalid",
        "app.internal-auth.token=internal-secret-999",
        "logging.file.name=target/test-logs/llm-service.log"
})
class InternalModelControllerTest {

    private static final String TOKEN = "internal-secret-999";

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private ModelClient modelClient;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    @Test
    void shouldRejectUnauthorizedRequestsBeforeEnteringController() throws Exception {
        String body = objectMapper.writeValueAsString(
                ModelGenerateRequest.fromModelInput(ModelInput.text("你好"))
        );

        HttpResponse<String> syncResponse = postJson(LlmInternalProtocol.PATH_GENERATE, body, null);
        HttpResponse<String> streamResponse = postJson(LlmInternalProtocol.PATH_GENERATE_STREAM, body, "bad-token");

        assertThat(syncResponse.statusCode()).isEqualTo(401);
        assertThat(objectMapper.readTree(syncResponse.body()).path("code").asText())
                .isEqualTo(LlmInternalProtocol.ERROR_CODE_UNAUTHORIZED);
        assertThat(streamResponse.statusCode()).isEqualTo(401);
        verify(modelClient, never()).generate(any());
        verify(modelClient, never()).generateStream(any(), any());
    }

    @Test
    void shouldReturn400BeforeOpeningStreamWhenMessageIsBlank() throws Exception {
        String blankBody = "{\"message\":\"   \"}";

        HttpResponse<String> syncResponse = postJson(LlmInternalProtocol.PATH_GENERATE, blankBody, TOKEN);
        HttpResponse<String> streamResponse = postJson(LlmInternalProtocol.PATH_GENERATE_STREAM, blankBody, TOKEN);

        assertThat(syncResponse.statusCode()).isEqualTo(400);
        assertThat(objectMapper.readTree(syncResponse.body()).path("code").asText())
                .isEqualTo(LlmInternalProtocol.ERROR_CODE_BAD_REQUEST);
        assertThat(streamResponse.statusCode()).isEqualTo(400);
        assertThat(streamResponse.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse(""))
                .contains(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        verify(modelClient, never()).generate(any());
        verify(modelClient, never()).generateStream(any(), any());
    }

    @Test
    void shouldForwardSyncGenerateAndPreserveHistoryAndOutputItems() throws Exception {
        ObjectNode rawItem = objectMapper.createObjectNode()
                .put("type", "function_call")
                .put("call_id", "call_9");
        ModelResult expected = new ModelResult(
                "",
                List.of(new ToolCall("call_9", "query_order", "{\"orderId\":\"10001\"}")),
                List.of(rawItem)
        );
        when(modelClient.generate(any(ModelInput.class))).thenReturn(expected);

        ModelInput input = ModelInput.text("系统提示词", "查询订单 10001")
                .withHistory(List.of(ConversationMessage.user("上一轮问题")));
        String body = objectMapper.writeValueAsString(ModelGenerateRequest.fromModelInput(input));

        HttpResponse<String> response = postJson(LlmInternalProtocol.PATH_GENERATE, body, TOKEN);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue(HttpHeaders.CACHE_CONTROL).orElse("")).contains("no-store");

        ModelGenerateResponse parsed = objectMapper.readValue(response.body(), ModelGenerateResponse.class);
        assertThat(parsed.toolCalls()).hasSize(1);
        assertThat(parsed.toolCalls().get(0).callId()).isEqualTo("call_9");
        assertThat(parsed.outputItems()).hasSize(1);
        assertThat(parsed.outputItems().get(0).path("call_id").asText()).isEqualTo("call_9");

        ArgumentCaptor<ModelInput> captor = ArgumentCaptor.forClass(ModelInput.class);
        verify(modelClient).generate(captor.capture());
        assertThat(captor.getValue().systemPrompt()).isEqualTo("系统提示词");
        assertThat(captor.getValue().history()).hasSize(1);
    }

    @Test
    void shouldMapSyncUpstreamFailureTo502WithoutLeakingInternalDetail() throws Exception {
        when(modelClient.generate(any(ModelInput.class)))
                .thenThrow(new IllegalStateException("Bearer sk-should-never-leak"));

        String body = objectMapper.writeValueAsString(
                ModelGenerateRequest.fromModelInput(ModelInput.text("你好"))
        );
        HttpResponse<String> response = postJson(LlmInternalProtocol.PATH_GENERATE, body, TOKEN);

        assertThat(response.statusCode()).isEqualTo(502);
        JsonNode problem = objectMapper.readTree(response.body());
        assertThat(problem.path("code").asText()).isEqualTo(LlmInternalProtocol.ERROR_CODE_UPSTREAM_ERROR);
        assertThat(response.body()).doesNotContain("sk-should-never-leak");
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldFlushFirstDeltaBeforeUpstreamCompletesAndSendCompletedFrame() throws Exception {
        CountDownLatch allowSecondDelta = new CountDownLatch(1);
        ObjectNode rawMessage = objectMapper.createObjectNode().put("type", "message");

        doAnswer(invocation -> {
            Consumer<String> onDelta = invocation.getArgument(1, Consumer.class);
            onDelta.accept("第一段");
            assertThat(allowSecondDelta.await(5, TimeUnit.SECONDS)).isTrue();
            onDelta.accept("第二段");
            return new ModelResult("第一段第二段", List.of(), List.of(rawMessage));
        }).when(modelClient).generateStream(any(ModelInput.class), any(Consumer.class));

        String body = objectMapper.writeValueAsString(
                ModelGenerateRequest.fromModelInput(ModelInput.text("流式提问"))
        );
        HttpRequest request = HttpRequest.newBuilder(endpoint(LlmInternalProtocol.PATH_GENERATE_STREAM))
                .timeout(Duration.ofSeconds(10))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE)
                .header(LlmInternalProtocol.HEADER_INTERNAL_TOKEN, TOKEN)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();

        HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse(""))
                .contains("text/event-stream");

        StringBuilder received = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String line;
            boolean sawFirstDeltaBeforeRelease = false;
            while ((line = reader.readLine()) != null) {
                received.append(line).append('\n');
                if (!sawFirstDeltaBeforeRelease && line.contains("第一段")) {
                    sawFirstDeltaBeforeRelease = true;
                    allowSecondDelta.countDown();
                }
            }
            assertThat(sawFirstDeltaBeforeRelease).isTrue();
        }

        String transcript = received.toString();
        assertThat(transcript).contains("event: " + LlmInternalProtocol.EVENT_DELTA);
        assertThat(transcript).contains("第一段");
        assertThat(transcript).contains("第二段");
        assertThat(transcript).contains("event: " + LlmInternalProtocol.EVENT_COMPLETED);
        assertThat(transcript).contains("\"outputItems\"");
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldEmitErrorEventAndNotCompletedWhenStreamFailsMidway() throws Exception {
        doAnswer(invocation -> {
            Consumer<String> onDelta = invocation.getArgument(1, Consumer.class);
            onDelta.accept("半截正文");
            throw new IllegalStateException("上游超时");
        }).when(modelClient).generateStream(any(ModelInput.class), any(Consumer.class));

        String body = objectMapper.writeValueAsString(
                ModelGenerateRequest.fromModelInput(ModelInput.text("流式失败测试"))
        );
        HttpResponse<String> response = postJson(LlmInternalProtocol.PATH_GENERATE_STREAM, body, TOKEN);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("event: " + LlmInternalProtocol.EVENT_DELTA);
        assertThat(response.body()).contains("半截正文");
        assertThat(response.body()).contains("event: " + LlmInternalProtocol.EVENT_ERROR);
        assertThat(response.body()).contains(LlmInternalProtocol.ERROR_CODE_UPSTREAM_ERROR);
        assertThat(response.body()).doesNotContain("event: " + LlmInternalProtocol.EVENT_COMPLETED);
    }

    private HttpResponse<String> postJson(String path, String jsonBody, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint(path))
                .timeout(Duration.ofSeconds(10))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
        if (token != null) {
            builder.header(LlmInternalProtocol.HEADER_INTERNAL_TOKEN, token);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private URI endpoint(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }
}
