package com.example.agent.business.chat.adapter.persistence.model;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/** 聊天消息持久化行对象。 */
@Getter
@Setter
public class ChatMessageRow {

    private String messageId;

    private String conversationId;

    private Integer seqNo;

    private String role;

    private String content;

    private String status;

    private LocalDateTime createdAt;
}