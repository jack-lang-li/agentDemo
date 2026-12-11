package com.example.agent.llm.service.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 模型服务内部接口鉴权配置。
 */
@ConfigurationProperties(prefix = "app.internal-auth")
public class LlmInternalAuthProperties {

    /** 服务间共享鉴权令牌，对应请求头 X-Internal-Token。 */
    private String token;

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }

    /** 校验并返回非空内部令牌；缺失时在启动期快速失败。 */
    public String requireValidToken() {
        if (token == null || token.isBlank()) {
            throw new IllegalStateException("app.internal-auth.token 不能为空，请配置 LLM_INTERNAL_TOKEN");
        }
        return token;
    }
}