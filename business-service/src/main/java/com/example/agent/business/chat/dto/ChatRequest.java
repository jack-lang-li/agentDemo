package com.example.agent.business.chat.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class ChatRequest {

    // 同时拒绝 null、空字符串和纯空白输入。
    @NotBlank(message = "message 不能为空")
    private String message;

    /** 可选会话 ID；为空时由服务端自动创建新会话并通过 X-Conversation-Id 返回。 */
    private String conversationId;
}
