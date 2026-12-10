package com.example.agent.business.chat.adapter.persistence.model;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/** Agent 工具调用轨迹持久化行对象。 */
@Getter
@Setter
public class ChatToolTraceRow {

    private String traceId;

    private String conversationId;

    private String assistantMessageId;

    private String callId;

    private String toolName;

    private String argumentsJson;

    private String resultJson;

    private String status;

    private Long durationMs;

    private LocalDateTime createdAt;
}