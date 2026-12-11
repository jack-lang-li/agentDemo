package com.example.agent.llm.api.protocol;

import com.example.agent.llm.api.model.ModelTurn;
import com.example.agent.llm.api.model.ToolResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 跨服务传输的已完成模型轮次及工具执行结果载体。
 */
public record ModelTurnPayload(
        ModelGenerateResponse response,
        List<ToolResult> toolResults) {

    public ModelTurnPayload {
        if (toolResults == null || toolResults.isEmpty()) {
            toolResults = List.of();
        } else {
            toolResults = Collections.unmodifiableList(new ArrayList<>(toolResults));
        }
    }

    /** 从领域对象 ModelTurn 构建跨服务载体。 */
    public static ModelTurnPayload from(ModelTurn turn) {
        Objects.requireNonNull(turn, "模型轮次不能为空");
        return new ModelTurnPayload(
                ModelGenerateResponse.fromModelResult(turn.response()),
                turn.toolResults()
        );
    }

    /** 校验并还原为领域对象 ModelTurn。 */
    public ModelTurn toModelTurn() {
        if (response == null) {
            throw new IllegalArgumentException("turns 中的 response 不能为空");
        }
        List<ToolResult> validatedResults = new ArrayList<>(toolResults.size());
        for (ToolResult item : toolResults) {
            if (item == null) {
                throw new IllegalArgumentException("turns 中的 toolResults 不能包含空元素");
            }
            validatedResults.add(item);
        }
        return new ModelTurn(response.toModelResult(), validatedResults);
    }
}