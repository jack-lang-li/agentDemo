package com.example.agent.llm.api.protocol;

/**
 * 内部 SSE 流式正文增量事件数据。
 */
public record ModelStreamDeltaEvent(String text) {

    public ModelStreamDeltaEvent {
        text = text == null ? "" : text;
    }
}