package com.example.agent.llm.api.protocol;

import com.example.agent.llm.api.model.ConversationMessage;
import com.example.agent.llm.api.model.ModelInput;
import com.example.agent.llm.api.model.ModelTool;
import com.example.agent.llm.api.model.ModelTurn;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 跨服务模型生成请求 DTO，同步与流式接口共用。
 */
public record ModelGenerateRequest(
        String systemPrompt,
        String message,
        List<ModelTool> tools,
        List<ModelTurnPayload> turns,
        List<ConversationMessagePayload> history) {

    public ModelGenerateRequest {
        tools = immutableCopy(tools);
        turns = immutableCopy(turns);
        history = immutableCopy(history);
    }

    /** 从业务侧 ModelInput 构建跨服务请求 DTO。 */
    public static ModelGenerateRequest fromModelInput(ModelInput input) {
        Objects.requireNonNull(input, "模型输入不能为空");

        List<ModelTurnPayload> turnPayloads = new ArrayList<>(input.turns().size());
        for (ModelTurn turn : input.turns()) {
            turnPayloads.add(ModelTurnPayload.from(turn));
        }

        List<ConversationMessagePayload> historyPayloads = new ArrayList<>(input.history().size());
        for (ConversationMessage item : input.history()) {
            historyPayloads.add(ConversationMessagePayload.from(item));
        }

        return new ModelGenerateRequest(
                input.systemPrompt(),
                input.message(),
                input.tools(),
                turnPayloads,
                historyPayloads
        );
    }

    /** 校验并还原为领域对象 ModelInput。 */
    public ModelInput toModelInput() {
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("message 不能为空");
        }
        return new ModelInput(
                systemPrompt,
                message,
                toModelTools(),
                toModelTurns(),
                toConversationHistory()
        );
    }

    private List<ModelTool> toModelTools() {
        List<ModelTool> result = new ArrayList<>(tools.size());
        for (ModelTool tool : tools) {
            if (tool == null) {
                throw new IllegalArgumentException("tools 中不能包含空元素");
            }
            result.add(tool);
        }
        return result;
    }

    private List<ModelTurn> toModelTurns() {
        List<ModelTurn> result = new ArrayList<>(turns.size());
        for (ModelTurnPayload turn : turns) {
            if (turn == null) {
                throw new IllegalArgumentException("turns 中不能包含空元素");
            }
            result.add(turn.toModelTurn());
        }
        return result;
    }

    private List<ConversationMessage> toConversationHistory() {
        List<ConversationMessage> result = new ArrayList<>(history.size());
        for (ConversationMessagePayload item : history) {
            if (item == null) {
                throw new IllegalArgumentException("history 中不能包含空元素");
            }
            result.add(item.toConversationMessage());
        }
        return result;
    }

    private static <T> List<T> immutableCopy(List<T> source) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        return Collections.unmodifiableList(new ArrayList<>(source));
    }
}