package com.example.agent.agent.tool.model;

/**
 * 单次工具执行的观测记录，供调用方持久化审计轨迹。
 *
 * @param callId 模型生成的调用 ID
 * @param toolName 工具名称（snake_case）
 * @param argumentsJson 模型传入的原始参数 JSON
 * @param resultJson 回传给模型的结构化结果 JSON
 * @param status 执行状态（SUCCESS 或 ERROR）
 * @param durationMs 本次工具执行耗时（毫秒）
 */
public record ToolTraceRecord(
        String callId,
        String toolName,
        String argumentsJson,
        String resultJson,
        String status,
        long durationMs) {
}