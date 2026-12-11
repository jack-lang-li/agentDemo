package com.example.agent.llm.service.web;

import com.example.agent.common.web.sse.SseWriter;
import com.example.agent.llm.api.ModelClient;
import com.example.agent.llm.api.model.ModelInput;
import com.example.agent.llm.api.model.ModelResult;
import com.example.agent.llm.api.protocol.LlmInternalProtocol;
import com.example.agent.llm.api.protocol.ModelGenerateRequest;
import com.example.agent.llm.api.protocol.ModelGenerateResponse;
import com.example.agent.llm.api.protocol.ModelStreamDeltaEvent;
import com.example.agent.llm.api.protocol.ModelStreamErrorEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * 内部模型生成 HTTP/SSE 入口，只做协议转换与流式透传，不持有任何业务逻辑或工具。
 */
@RestController
@RequestMapping("/internal/v1/model")
public class InternalModelController {

    private static final Logger logger = LoggerFactory.getLogger(InternalModelController.class);

    private final ModelClient modelClient;
    private final ObjectMapper objectMapper;

    public InternalModelController(ModelClient modelClient, ObjectMapper objectMapper) {
        this.modelClient = Objects.requireNonNull(modelClient, "modelClient 不能为空");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper 不能为空");
    }

    /** 同步调用上游模型，返回完整正文、工具请求与续接 outputItems。 */
    @PostMapping("/generate")
    public ResponseEntity<ModelGenerateResponse> generate(
            @RequestBody ModelGenerateRequest request) {

        ModelInput input = requireModelInput(request);
        ModelResult result = modelClient.generate(input);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ModelGenerateResponse.fromModelResult(result));
    }

    /** 流式调用上游模型，实时透传 delta，完成后发送完整 completed 事件。 */
    @PostMapping(
            value = "/generate/stream",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE
    )
    public ResponseEntity<StreamingResponseBody> generateStream(
            @RequestBody ModelGenerateRequest request) {

        // 在请求线程内先校验入参，非法请求直接返回 400 ProblemDetail，不打开 SSE 流。
        ModelInput input = requireModelInput(request);
        StreamingResponseBody body = outputStream -> streamGenerate(input, outputStream);

        return ResponseEntity.ok()
                .contentType(new MediaType("text", "event-stream", StandardCharsets.UTF_8))
                .header(HttpHeaders.CACHE_CONTROL, "no-cache, no-transform")
                .header("X-Accel-Buffering", "no")
                .body(body);
    }

    private ModelInput requireModelInput(ModelGenerateRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        return request.toModelInput();
    }

    /** 在异步流线程内执行上游流式调用并透传内部三事件协议。 */
    private void streamGenerate(ModelInput input, OutputStream outputStream) throws IOException {
        SseWriter writer = new SseWriter(outputStream, objectMapper);
        try {
            ModelResult result = modelClient.generateStream(
                    input,
                    text -> writer.send(
                            LlmInternalProtocol.EVENT_DELTA,
                            new ModelStreamDeltaEvent(text)
                    )
            );
            writer.send(
                    LlmInternalProtocol.EVENT_COMPLETED,
                    ModelGenerateResponse.fromModelResult(result)
            );
        } catch (UncheckedIOException exception) {
            // 下游客户端已断开或取消连接，向上传播写入异常以立即终止流。
            logger.debug("内部模型流式连接已断开或写入失败");
            throw exception.getCause();
        } catch (Exception exception) {
            logger.error("上游模型流式调用失败", exception);
            try {
                writer.send(
                        LlmInternalProtocol.EVENT_ERROR,
                        new ModelStreamErrorEvent(
                                LlmInternalProtocol.ERROR_CODE_UPSTREAM_ERROR,
                                "模型流式生成失败"
                        )
                );
            } catch (UncheckedIOException writeException) {
                throw writeException.getCause();
            }
        }
    }
}