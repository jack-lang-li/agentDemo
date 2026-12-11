package com.example.agent.llm.api.protocol;

/**
 * 内部 SSE 流式失败事件数据。
 */
public record ModelStreamErrorEvent(String code, String message) {

    public ModelStreamErrorEvent {
        if (code == null || code.isBlank()) {
            code = LlmInternalProtocol.ERROR_CODE_UPSTREAM_ERROR;
        }
        if (message == null || message.isBlank()) {
            message = "模型流式生成失败";
        }
    }
}