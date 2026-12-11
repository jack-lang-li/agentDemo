package com.example.agent.llm.client;

import com.example.agent.llm.api.ModelClient;
import com.example.agent.llm.api.model.ModelInput;
import com.example.agent.llm.api.model.ModelResult;
import com.example.agent.llm.api.protocol.LlmInternalProtocol;
import com.example.agent.llm.api.protocol.ModelGenerateRequest;
import com.example.agent.llm.api.protocol.ModelGenerateResponse;
import com.example.agent.llm.client.config.LlmClientProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 基于 Spring RestClient 的远程 ModelClient 实现。
 *
 * <p>同步与流式使用彼此独立的 RestClient；流式通道不包装任何响应缓冲，
 * 且不对业务回调抛出的 UncheckedIOException 做吞没，确保下游断连可及时向上传播。</p>
 */
public class RemoteModelClient implements ModelClient {

    private static final Logger logger = LoggerFactory.getLogger(RemoteModelClient.class);
    private static final int MAX_ERROR_BODY_BYTES = 4096;

    private final String baseUrl;
    private final String internalToken;
    private final RestClient blockingRestClient;
    private final RestClient streamRestClient;
    private final RemoteModelStreamReader streamReader;
    private final ObjectMapper objectMapper;

    public RemoteModelClient(
            LlmClientProperties properties,
            @Qualifier("llmBlockingRestClient") RestClient blockingRestClient,
            @Qualifier("llmStreamRestClient") RestClient streamRestClient,
            RemoteModelStreamReader streamReader,
            ObjectMapper objectMapper) {

        Objects.requireNonNull(properties, "properties 不能为空");
        this.baseUrl = properties.requireNormalizedBaseUrl();
        this.internalToken = properties.requireInternalToken();
        this.blockingRestClient = Objects.requireNonNull(blockingRestClient, "blockingRestClient 不能为空");
        this.streamRestClient = Objects.requireNonNull(streamRestClient, "streamRestClient 不能为空");
        this.streamReader = Objects.requireNonNull(streamReader, "streamReader 不能为空");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper 不能为空");
    }

    @Override
    public ModelResult generate(ModelInput input) {
        Objects.requireNonNull(input, "模型输入不能为空");
        ModelGenerateRequest payload = ModelGenerateRequest.fromModelInput(input);
        String targetUrl = baseUrl + LlmInternalProtocol.PATH_GENERATE;

        try {
            return blockingRestClient.post()
                    .uri(targetUrl)
                    .header(LlmInternalProtocol.HEADER_INTERNAL_TOKEN, internalToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON, MediaType.APPLICATION_PROBLEM_JSON)
                    .body(payload)
                    .exchange((request, response) -> handleSyncResponse(response));
        } catch (RemoteModelCallException exception) {
            throw exception;
        } catch (RestClientException exception) {
            logger.error("远程模型同步调用失败：url={}", targetUrl, exception);
            throw new RemoteModelCallException("远程模型同步调用失败", exception);
        }
    }

    @Override
    public ModelResult generateStream(ModelInput input, Consumer<String> onDelta) {
        Objects.requireNonNull(input, "模型输入不能为空");
        Objects.requireNonNull(onDelta, "正文回调不能为空");
        ModelGenerateRequest payload = ModelGenerateRequest.fromModelInput(input);
        String targetUrl = baseUrl + LlmInternalProtocol.PATH_GENERATE_STREAM;

        try {
            return streamRestClient.post()
                    .uri(targetUrl)
                    .header(LlmInternalProtocol.HEADER_INTERNAL_TOKEN, internalToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.TEXT_EVENT_STREAM, MediaType.APPLICATION_PROBLEM_JSON)
                    .body(payload)
                    .exchange((request, response) -> handleStreamResponse(response, onDelta));
        } catch (RemoteModelCallException exception) {
            throw exception;
        } catch (RestClientException exception) {
            logger.error("远程模型流式调用失败：url={}", targetUrl, exception);
            throw new RemoteModelCallException("远程模型流式调用失败", exception);
        }
    }

    private ModelResult handleSyncResponse(ConvertibleClientHttpResponse response) throws IOException {
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw buildHttpError(response);
        }
        int status = response.getStatusCode().value();
        try {
            ModelGenerateResponse body = objectMapper.readValue(
                    response.getBody(), ModelGenerateResponse.class
            );
            if (body == null) {
                throw new RemoteModelCallException(status, null, "模型服务返回空响应");
            }
            return body.toModelResult();
        } catch (JsonProcessingException exception) {
            throw new RemoteModelCallException(status, null, "模型服务同步响应解析失败", exception);
        }
    }

    private ModelResult handleStreamResponse(
            ConvertibleClientHttpResponse response,
            Consumer<String> onDelta) throws IOException {

        if (!response.getStatusCode().is2xxSuccessful()) {
            throw buildHttpError(response);
        }
        MediaType contentType = response.getHeaders().getContentType();
        if (contentType == null || !MediaType.TEXT_EVENT_STREAM.isCompatibleWith(contentType)) {
            int status = response.getStatusCode().value();
            throw new RemoteModelCallException(status, null, "模型服务未返回 text/event-stream");
        }
        // 必须在 exchange 回调内完成流式消费，返回后 RestClient 会立即关闭底层响应流。
        return streamReader.read(response.getBody(), onDelta);
    }

    /** 尝试解析 ProblemDetail 错误体提取 code 与 detail，解析失败则退回通用状态说明。 */
    private RemoteModelCallException buildHttpError(ConvertibleClientHttpResponse response) throws IOException {
        int status = response.getStatusCode().value();
        String fallback = "模型服务请求失败，HTTP 状态码：" + status;
        byte[] bytes = response.getBody().readNBytes(MAX_ERROR_BODY_BYTES);
        if (bytes.length == 0) {
            return new RemoteModelCallException(status, null, fallback);
        }

        String raw = new String(bytes, StandardCharsets.UTF_8);
        try {
            JsonNode node = objectMapper.readTree(raw);
            if (node != null && node.isObject()) {
                String code = textOrNull(node.path("code"));
                String detail = textOrNull(node.path("detail"));
                if (detail == null) {
                    detail = textOrNull(node.path("message"));
                }
                return new RemoteModelCallException(status, code, detail != null ? detail : fallback);
            }
        } catch (JsonProcessingException ignored) {
            // 非 JSON 错误体直接退回状态码说明，避免泄露代理层 HTML。
        }
        return new RemoteModelCallException(status, null, fallback);
    }

    private String textOrNull(JsonNode node) {
        if (node == null || !node.isTextual()) {
            return null;
        }
        String text = node.asText();
        return text.isBlank() ? null : text;
    }
}