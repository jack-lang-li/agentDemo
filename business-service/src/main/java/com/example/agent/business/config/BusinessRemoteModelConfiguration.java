package com.example.agent.business.config;

import com.example.agent.llm.client.config.LlmClientConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * 业务服务远程模型客户端装配入口：仅显式导入 llm-client，
 * 不直接依赖上游模型协议适配库或 llm-service 可执行应用。
 */
@Configuration(proxyBeanMethods = false)
@Import(LlmClientConfiguration.class)
public class BusinessRemoteModelConfiguration {
}