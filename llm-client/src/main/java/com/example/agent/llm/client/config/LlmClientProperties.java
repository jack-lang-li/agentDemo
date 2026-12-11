package com.example.agent.llm.client.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 远程模型服务客户端配置。
 */
@ConfigurationProperties(prefix = "agent.llm.client")
public class LlmClientProperties {

    /** 模型服务基础地址，例如 http://localhost:8081。 */
    private String baseUrl = "http://localhost:8081";

    /** 服务间鉴权令牌，对应 llm-service 的 X-Internal-Token。 */
    private String internalToken;

    /** 建连超时（毫秒），同步与流式共用。 */
    private int connectTimeoutMillis = 10_000;

    /** 读超时（毫秒）；流式下指相邻数据块之间的最大等待时间，略大于服务端上游超时。 */
    private int readTimeoutMillis = 120_000;

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getInternalToken() {
        return internalToken;
    }

    public void setInternalToken(String internalToken) {
        this.internalToken = internalToken;
    }

    public int getConnectTimeoutMillis() {
        return connectTimeoutMillis;
    }

    public void setConnectTimeoutMillis(int connectTimeoutMillis) {
        this.connectTimeoutMillis = connectTimeoutMillis;
    }

    public int getReadTimeoutMillis() {
        return readTimeoutMillis;
    }

    public void setReadTimeoutMillis(int readTimeoutMillis) {
        this.readTimeoutMillis = readTimeoutMillis;
    }

    /** 启动或构造期校验全部关键配置项，缺失时快速失败。 */
    public void validate() {
        requireNormalizedBaseUrl();
        requireInternalToken();
        if (connectTimeoutMillis <= 0) {
            throw new IllegalStateException("agent.llm.client.connect-timeout-millis 必须大于 0");
        }
        if (readTimeoutMillis <= 0) {
            throw new IllegalStateException("agent.llm.client.read-timeout-millis 必须大于 0");
        }
    }

    /** 校验并返回去除末尾斜杠的基础地址。 */
    public String requireNormalizedBaseUrl() {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalStateException("agent.llm.client.base-url 不能为空");
        }
        String trimmed = baseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.isEmpty()) {
            throw new IllegalStateException("agent.llm.client.base-url 不合法");
        }
        return trimmed;
    }

    /** 校验并返回非空内部令牌。 */
    public String requireInternalToken() {
        if (internalToken == null || internalToken.isBlank()) {
            throw new IllegalStateException("agent.llm.client.internal-token 不能为空，请配置 LLM_INTERNAL_TOKEN");
        }
        return internalToken;
    }
}