package com.example.agent.business.chat.application.model;

import com.example.agent.llm.api.model.ConversationMessage;

import java.util.List;

/**
 * 单轮聊天开始前的准备结果：确定的会话 ID 与按时间正序排列的历史消息。
 */
public record PreparedChatTurn(
        String conversationId,
        List<ConversationMessage> history) {

    public PreparedChatTurn {
        history = history == null ? List.of() : List.copyOf(history);
    }
}