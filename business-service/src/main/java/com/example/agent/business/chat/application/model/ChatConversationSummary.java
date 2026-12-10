package com.example.agent.business.chat.application.model;

import java.time.LocalDateTime;

/** 会话列表与新建会话返回摘要。 */
public record ChatConversationSummary(
        String conversationId,
        String channelCode,
        String title,
        LocalDateTime lastMessageAt,
        LocalDateTime createdAt) {
}