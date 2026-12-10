package com.example.agent.business.chat.application.model;

import java.time.LocalDateTime;
import java.util.List;

/** 会话详情：会话摘要及按序号排列的消息列表（每条助手消息附带工具轨迹）。 */
public record ChatConversationDetail(
        ChatConversationSummary conversation,
        List<MessageItem> messages) {

    public record MessageItem(
            String messageId,
            int seqNo,
            String role,
            String content,
            String status,
            LocalDateTime createdAt,
            List<ToolTraceItem> toolTraces) {
    }

    public record ToolTraceItem(
            String traceId,
            String callId,
            String toolName,
            String argumentsJson,
            String resultJson,
            String status,
            long durationMs,
            LocalDateTime createdAt) {
    }
}