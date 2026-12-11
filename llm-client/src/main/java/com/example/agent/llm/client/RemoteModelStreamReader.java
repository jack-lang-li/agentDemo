package com.example.agent.llm.client;

import com.example.agent.llm.api.model.ModelResult;
import com.example.agent.llm.api.protocol.LlmInternalProtocol;
import com.example.agent.llm.api.protocol.ModelGenerateResponse;
import com.example.agent.llm.api.protocol.ModelStreamDeltaEvent;
import com.example.agent.llm.api.protocol.ModelStreamErrorEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * llm-service 内部三事件 SSE 流解析器（delta / completed / error）。
 *
 * <p>采用 UTF-8 逐行读取，不做整段响应缓冲；收到 delta 立即回调，
 * 必须收到 completed 事件才返回成功结果，提前 EOF 或 error 均抛异常。</p>
 */
public class RemoteModelStreamReader {

    private final ObjectMapper objectMapper;

    public RemoteModelStreamReader(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper 不能为空");
    }

    /** 在 HTTP exchange 生命周期内消费流式响应，完成后返回完整 ModelResult。 */
    public ModelResult read(InputStream inputStream, Consumer<String> onDelta) throws IOException {
        Objects.requireNonNull(inputStream, "流式输入流不能为空");
        Objects.requireNonNull(onDelta, "正文回调不能为空");

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
            String eventName = "";
            StringBuilder data = new StringBuilder();
            boolean hasData = false;
            String line;

            while ((line = reader.readLine()) != null) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new IOException("远程模型流式请求已中断");
                }
                if (line.isEmpty()) {
                    if (hasData) {
                        ModelResult completed = consumeEvent(eventName, data.toString(), onDelta);
                        if (completed != null) {
                            return completed;
                        }
                    }
                    eventName = "";
                    data.setLength(0);
                    hasData = false;
                } else if (line.startsWith(":")) {
                    // 忽略 SSE 注释心跳行。
                    continue;
                } else if (line.startsWith("event:")) {
                    eventName = line.substring(6).trim();
                } else if (line.startsWith("data:")) {
                    appendDataLine(data, line, hasData);
                    hasData = true;
                }
            }

            if (hasData) {
                ModelResult completed = consumeEvent(eventName, data.toString(), onDelta);
                if (completed != null) {
                    return completed;
                }
            }
        }
        throw new RemoteModelCallException("模型服务流式连接提前结束，未收到完成事件");
    }

    private void appendDataLine(StringBuilder data, String line, boolean hasData) {
        String value = line.substring(5);
        if (value.startsWith(" ")) {
            value = value.substring(1);
        }
        if (hasData) {
            data.append('\n');
        }
        data.append(value);
    }

    private ModelResult consumeEvent(String eventName, String data, Consumer<String> onDelta) {
        if (data.isBlank()) {
            return null;
        }
        if (LlmInternalProtocol.EVENT_DELTA.equals(eventName)) {
            ModelStreamDeltaEvent delta = parseJson(data, ModelStreamDeltaEvent.class, eventName);
            if (!delta.text().isEmpty()) {
                onDelta.accept(delta.text());
            }
            return null;
        }
        if (LlmInternalProtocol.EVENT_COMPLETED.equals(eventName)) {
            ModelGenerateResponse response = parseJson(data, ModelGenerateResponse.class, eventName);
            return response.toModelResult();
        }
        if (LlmInternalProtocol.EVENT_ERROR.equals(eventName)) {
            ModelStreamErrorEvent error = parseJson(data, ModelStreamErrorEvent.class, eventName);
            throw new RemoteModelCallException(null, error.code(), error.message());
        }
        // 忽略未来扩展的未知事件名，保证向后兼容。
        return null;
    }

    private <T> T parseJson(String raw, Class<T> targetType, String eventName) {
        try {
            T parsed = objectMapper.readValue(raw, targetType);
            if (parsed == null) {
                throw new RemoteModelCallException("模型服务流式事件为空：" + eventName);
            }
            return parsed;
        } catch (JsonProcessingException exception) {
            throw new RemoteModelCallException("模型服务流式事件解析失败：" + eventName, exception);
        }
    }
}