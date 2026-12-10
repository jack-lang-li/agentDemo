package com.example.agent.agent.tool;

import com.example.agent.agent.tool.enums.ToolErrorCode;
import com.example.agent.agent.tool.model.ToolTraceRecord;
import com.example.agent.llm.api.model.ToolCall;
import com.example.agent.agent.tool.model.ToolExecutionResult;
import com.example.agent.llm.api.model.ToolResult;
import com.example.agent.agent.tool.exception.InvalidToolArgumentsException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.function.Consumer;

/**
 * 公共工具执行能力：校验模型调用、限定本次可用工具、执行并序列化结果。
 *
 * <p>此类不包含订单、物流等业务判断，也不拼装模型平台的历史消息字段。
 * 先检查本轮所有调用的名称和参数 JSON 结构，再执行任何工具，减少后一个请求明显无效时
 * 前一个工具已经发生业务操作的情况。业务执行自身的失败不具备跨工具事务回滚能力。</p>
 */
@RequiredArgsConstructor
public class ToolCallExecutor {

    private static final Logger logger = LoggerFactory.getLogger(ToolCallExecutor.class);

    private final ObjectMapper objectMapper;

    /**
     * 按模型给出的顺序执行本轮工具，每个结果保留原 callId 供下一轮关联。
     *
     * @param calls 本轮完整模型响应中提取的调用请求
     * @param registry 本次业务显式开放的工具集合
     * @return 业务结果的 JSON 文本列表，顺序与请求一致
     */
    public List<ToolResult> execute(List<ToolCall> calls, ToolRegistry registry) {
        return execute(calls, registry, trace -> { });
    }

    /**
     * 按模型给出的顺序执行本轮工具，并在每次执行完成后通过回调输出轨迹记录。
     */
    public List<ToolResult> execute(
            List<ToolCall> calls,
            ToolRegistry registry,
            Consumer<ToolTraceRecord> onToolTrace) {

        Objects.requireNonNull(onToolTrace, "工具轨迹回调不能为空");

        List<PreparedCall> prepared = prepareCalls(calls, registry);
        List<ToolResult> results = new ArrayList<>();
        for (PreparedCall item : prepared) {
            results.add(executeSingle(item, onToolTrace));
        }
        return List.copyOf(results);
    }

    /** 先校验本轮所有工具调用的 callId、注册范围与 JSON 对象格式，再执行业务工具。 */
    private List<PreparedCall> prepareCalls(List<ToolCall> calls, ToolRegistry registry) {
        List<PreparedCall> prepared = new ArrayList<>();
        Set<String> callIds = new HashSet<>();

        for (ToolCall call : calls) {
            if (call.callId() == null || call.callId().isBlank()) {
                throw new IllegalArgumentException("工具调用缺少call_id");
            }
            if (!callIds.add(call.callId())) {
                throw new IllegalArgumentException("本轮工具调用的call_id重复：" + call.callId());
            }

            AgentTool tool = registry.getRequired(call.name());
            if (call.arguments() == null) {
                throw new IllegalArgumentException("工具调用缺少参数");
            }

            JsonNode arguments = parseArgumentsObject(call.arguments());
            prepared.add(new PreparedCall(call, tool, arguments));
        }

        return prepared;
    }

    private JsonNode parseArgumentsObject(String rawArguments) {
        JsonNode arguments;
        try {
            arguments = objectMapper.readTree(rawArguments);
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("工具参数不是合法JSON", exception);
        }

        if (arguments == null || !arguments.isObject()) {
            throw new IllegalArgumentException("工具参数必须是JSON对象");
        }
        return arguments;
    }

    /** 执行单个工具、统计耗时，并通过回调输出本次工具轨迹。 */
    private ToolResult executeSingle(
            PreparedCall item,
            Consumer<ToolTraceRecord> onToolTrace) {

        long startNanos = System.nanoTime();
        ToolExecutionResult executionResult;

        try {
            Object businessData = item.tool().execute(item.arguments());
            executionResult = ToolExecutionResult.success(businessData);
        } catch (InvalidToolArgumentsException exception) {
            executionResult = ToolExecutionResult.failure(
                    ToolErrorCode.INVALID_ARGUMENTS,
                    exception.getMessage()
            );
            logger.warn(
                    "工具参数校验失败：name={}, callId={}, message={}",
                    item.call().name(),
                    item.call().callId(),
                    exception.getMessage()
            );
        }

        long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
        String output = serializeResult(executionResult);
        String status = executionResult.status().getValue();

        onToolTrace.accept(new ToolTraceRecord(
                item.call().callId(),
                item.call().name(),
                item.call().arguments(),
                output,
                status,
                durationMs
        ));

        logger.info(
                "工具执行完成：name={}, callId={}, status={}",
                item.call().name(),
                item.call().callId(),
                status
        );
        return new ToolResult(item.call().callId(), output);
    }

    private String serializeResult(ToolExecutionResult executionResult) {
        try {
            return objectMapper.writeValueAsString(executionResult);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("工具结果序列化失败", exception);
        }
    }

    private record PreparedCall(ToolCall call, AgentTool tool, JsonNode arguments) {
    }
}
