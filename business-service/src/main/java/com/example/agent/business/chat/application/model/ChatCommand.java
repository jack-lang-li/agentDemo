package com.example.agent.business.chat.application.model;

import com.example.agent.business.security.authorization.CallerAuthorization;
import com.example.agent.common.core.context.CallerContext;
import com.example.agent.common.core.context.CallerType;
import com.example.agent.llm.api.model.ConversationMessage;

import java.util.List;

/**
 * 一次聊天执行所需的业务参数。
 *
 * 命令、授权快照与历史消息均不可变，适合显式传入 SSE 异步执行。
 */
public record ChatCommand(
        String message,
        CallerAuthorization authorization,
        String conversationId,
        List<ConversationMessage> history) {

    public ChatCommand {
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("message 不能为空");
        }
        if (authorization == null) {
            throw new IllegalArgumentException("authorization 不能为空");
        }
        if (authorization.caller().callerType() != CallerType.USER) {
            throw new IllegalArgumentException("当前聊天仅支持 USER 类型调用者");
        }
        history = history == null ? List.of() : List.copyOf(history);
    }

    /** 兼容既有 2 参构造，默认不携带会话 ID 与历史消息。 */
    public ChatCommand(String message, CallerAuthorization authorization) {
        this(message, authorization, null, List.of());
    }

    /** 身份由同一份授权快照提供，避免分别保存两份身份而出现不一致。 */
    public CallerContext caller() {
        return authorization.caller();
    }
}