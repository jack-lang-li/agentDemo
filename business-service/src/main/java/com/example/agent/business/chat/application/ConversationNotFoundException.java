package com.example.agent.business.chat.application;

/**
 * 会话不存在或不属于当前用户时抛出。
 * 对外统一表现为 404，不泄露其他用户会话的存在性。
 */
public class ConversationNotFoundException extends RuntimeException {

    public ConversationNotFoundException(String conversationId) {
        super("会话不存在或无权访问：" + conversationId);
    }
}