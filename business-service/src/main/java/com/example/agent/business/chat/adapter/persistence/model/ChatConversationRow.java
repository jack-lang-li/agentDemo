package com.example.agent.business.chat.adapter.persistence.model;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/** 聊天会话持久化行对象（租户列由服务端拦截器统一处理）。 */
@Getter
@Setter
public class ChatConversationRow {

    private String conversationId;

    private String ownerUserId;

    private String channelCode;

    private String title;

    private LocalDateTime lastMessageAt;

    private LocalDateTime createdAt;
}