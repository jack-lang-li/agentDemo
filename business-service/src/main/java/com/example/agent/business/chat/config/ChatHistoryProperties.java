package com.example.agent.business.chat.config;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 聊天历史记忆窗口配置。
 */
@Component
@ConfigurationProperties(prefix = "app.chat.history")
public class ChatHistoryProperties {

    /** 每次多轮对话默认附带最近多少条已完成历史消息。 */
    private int maxMessages = 20;

    public int getMaxMessages() {
        return maxMessages;
    }

    public void setMaxMessages(int maxMessages) {
        if (maxMessages < 0 || maxMessages > 100) {
            throw new IllegalArgumentException(
                    "app.chat.history.max-messages 必须在 0 到 100 之间"
            );
        }
        this.maxMessages = maxMessages;
    }
}
