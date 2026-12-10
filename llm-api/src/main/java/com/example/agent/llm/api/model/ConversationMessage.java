package com.example.agent.llm.api.model;

/**
 * 跨请求历史对话中的单条文本消息（纯契约，不绑定数据库结构）。
 *
 * @param role 仅支持 "user" 或 "assistant"
 * @param content 消息正文
 */
public record ConversationMessage(String role, String content) {

    public static final String ROLE_USER = "user";
    public static final String ROLE_ASSISTANT = "assistant";

    public ConversationMessage {
        boolean validRole = ROLE_USER.equals(role) || ROLE_ASSISTANT.equals(role);
        if (!validRole) {
            throw new IllegalArgumentException("历史消息 role 仅支持 user 或 assistant");
        }
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("历史消息 content 不能为空");
        }
    }

    public static ConversationMessage user(String content) {
        return new ConversationMessage(ROLE_USER, content);
    }

    public static ConversationMessage assistant(String content) {
        return new ConversationMessage(ROLE_ASSISTANT, content);
    }
}