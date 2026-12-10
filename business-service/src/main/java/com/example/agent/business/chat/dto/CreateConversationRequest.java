package com.example.agent.business.chat.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

/**
 * 新建聊天会话请求体。
 */
@Data
public class CreateConversationRequest {

    @NotBlank(message = "channelCode 不能为空")
    @Pattern(
            regexp = "local-agent|dify-workflow",
            message = "channelCode 仅支持 local-agent 或 dify-workflow"
    )
    private String channelCode;

    /** 可选会话标题；缺省时服务端设为“新对话”。 */
    private String title;
}