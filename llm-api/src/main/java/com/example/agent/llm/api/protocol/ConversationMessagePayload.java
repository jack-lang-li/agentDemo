package com.example.agent.llm.api.protocol;

import com.example.agent.llm.api.model.ConversationMessage;

import java.util.Objects;

/**
 * 跨服务传输的跨轮历史对话消息载体。
 */
public record ConversationMessagePayload(String role, String content) {

    /** 从领域对象构建跨服务传输载体。 */
    public static ConversationMessagePayload from(ConversationMessage message) {
        Objects.requireNonNull(message, "历史消息不能为空");
        return new ConversationMessagePayload(message.role(), message.content());
    }

    /** 校验并还原为领域对象 ConversationMessage。 */
    public ConversationMessage toConversationMessage() {
        return new ConversationMessage(role, content);
    }
}