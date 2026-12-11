package com.example.agent.llm.api.protocol;

import com.example.agent.llm.api.model.ModelResult;
import com.example.agent.llm.api.model.ToolCall;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 跨服务模型生成响应 DTO，同时作为同步接口响应体和流式 completed 事件数据。
 */
public record ModelGenerateResponse(
        String text,
        List<ToolCall> toolCalls,
        List<JsonNode> outputItems) {

    public ModelGenerateResponse {
        text = text == null ? "" : text;
        toolCalls = copyToolCalls(toolCalls);
        outputItems = copyOutputItems(outputItems);
    }

    @Override
    public List<JsonNode> outputItems() {
        return copyOutputItems(outputItems);
    }

    /** 从领域对象 ModelResult 构建响应 DTO。 */
    public static ModelGenerateResponse fromModelResult(ModelResult result) {
        Objects.requireNonNull(result, "模型结果不能为空");
        return new ModelGenerateResponse(
                result.text(),
                result.toolCalls(),
                result.outputItems()
        );
    }

    /** 还原为领域对象 ModelResult。 */
    public ModelResult toModelResult() {
        return new ModelResult(text, toolCalls, outputItems);
    }

    private static List<ToolCall> copyToolCalls(List<ToolCall> source) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        List<ToolCall> copied = new ArrayList<>(source.size());
        for (ToolCall item : source) {
            if (item == null) {
                throw new IllegalArgumentException("toolCalls 中不能包含空元素");
            }
            copied.add(item);
        }
        return List.copyOf(copied);
    }

    private static List<JsonNode> copyOutputItems(List<JsonNode> source) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        List<JsonNode> copied = new ArrayList<>(source.size());
        for (JsonNode item : source) {
            if (item == null) {
                throw new IllegalArgumentException("outputItems 中不能包含空元素");
            }
            copied.add(item.deepCopy());
        }
        return List.copyOf(copied);
    }
}