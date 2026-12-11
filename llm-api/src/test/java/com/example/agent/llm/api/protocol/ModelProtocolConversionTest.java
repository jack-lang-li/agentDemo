package com.example.agent.llm.api.protocol;

import com.example.agent.llm.api.model.ConversationMessage;
import com.example.agent.llm.api.model.ModelInput;
import com.example.agent.llm.api.model.ModelResult;
import com.example.agent.llm.api.model.ModelTool;
import com.example.agent.llm.api.model.ToolCall;
import com.example.agent.llm.api.model.ToolResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证跨服务内部协议 DTO 的领域转换、Jackson 往返序列化、深拷贝隔离与参数校验。
 */
class ModelProtocolConversionTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldRoundTripFullModelInputWithToolsHistoryAndTurns() throws Exception {
        ModelTool tool = new ModelTool();
        tool.setType("function");
        tool.setName("query_order");
        tool.setDescription("查询订单");
        tool.setParameters(Map.of(
                "type", "object",
                "properties", Map.of("orderId", Map.of("type", "string")),
                "required", List.of("orderId")
        ));

        ObjectNode rawReasoning = objectMapper.createObjectNode()
                .put("type", "reasoning")
                .put("id", "rs_001");
        ObjectNode rawFunctionCall = objectMapper.createObjectNode()
                .put("type", "function_call")
                .put("call_id", "call_001")
                .put("name", "query_order")
                .put("arguments", "{\"orderId\":\"10001\"}");

        ModelResult previousResponse = new ModelResult(
                "",
                List.of(new ToolCall("call_001", "query_order", "{\"orderId\":\"10001\"}")),
                List.of(rawReasoning, rawFunctionCall)
        );
        List<ToolResult> toolResults = List.of(
                new ToolResult("call_001", "{\"found\":true,\"trackingNo\":\"SF10001\"}")
        );

        ModelInput input = ModelInput.text("你是电商售后助手", "继续帮我查物流")
                .withTools(List.of(tool))
                .withHistory(List.of(
                        ConversationMessage.user("查一下订单 10001"),
                        ConversationMessage.assistant("订单 10001 已发货，运单号 SF10001")
                ))
                .appendTurn(previousResponse, toolResults);

        ModelGenerateRequest request = ModelGenerateRequest.fromModelInput(input);
        String json = objectMapper.writeValueAsString(request);
        ModelGenerateRequest restoredRequest = objectMapper.readValue(json, ModelGenerateRequest.class);
        ModelInput restored = restoredRequest.toModelInput();

        assertEquals("你是电商售后助手", restored.systemPrompt());
        assertEquals("继续帮我查物流", restored.message());
        assertEquals(1, restored.tools().size());
        assertEquals("query_order", restored.tools().get(0).getName());
        assertEquals(2, restored.history().size());
        assertEquals("user", restored.history().get(0).role());
        assertEquals("assistant", restored.history().get(1).role());
        assertEquals(1, restored.turns().size());
        assertEquals("call_001", restored.turns().get(0).response().toolCalls().get(0).callId());
        assertEquals(2, restored.turns().get(0).response().outputItems().size());
        assertEquals("rs_001", restored.turns().get(0).response().outputItems().get(0).path("id").asText());
        assertEquals("{\"found\":true,\"trackingNo\":\"SF10001\"}",
                restored.turns().get(0).toolResults().get(0).output());
    }

    @Test
    void shouldDeepCopyOutputItemsInModelGenerateResponse() throws Exception {
        ObjectNode item = objectMapper.createObjectNode().put("type", "message").put("text", "原始文本");
        ModelGenerateResponse response = new ModelGenerateResponse("回答", List.of(), List.of(item));

        item.put("text", "外部被篡改");
        assertEquals("原始文本", response.outputItems().get(0).path("text").asText());

        ((ObjectNode) response.outputItems().get(0)).put("text", "读取后被篡改");
        assertEquals("原始文本", response.outputItems().get(0).path("text").asText());

        String json = objectMapper.writeValueAsString(response);
        ModelGenerateResponse deserialized = objectMapper.readValue(json, ModelGenerateResponse.class);
        ModelResult modelResult = deserialized.toModelResult();
        assertEquals("回答", modelResult.text());
        assertEquals(1, modelResult.outputItems().size());
        assertNotEquals("外部被篡改", modelResult.outputItems().get(0).path("text").asText());
    }

    @Test
    void shouldTolerateOmittedOptionalListsWhenDeserializingRequest() throws Exception {
        ModelGenerateRequest request = objectMapper.readValue(
                "{\"message\":\"你好\"}",
                ModelGenerateRequest.class
        );
        ModelInput input = request.toModelInput();

        assertEquals("你好", input.message());
        assertTrue(input.tools().isEmpty());
        assertTrue(input.turns().isEmpty());
        assertTrue(input.history().isEmpty());
    }

    @Test
    void shouldRejectInvalidRequestFieldsOnConversion() {
        ModelGenerateRequest blankMessage = new ModelGenerateRequest(null, "   ", null, null, null);
        assertThrows(IllegalArgumentException.class, blankMessage::toModelInput);

        ModelGenerateRequest invalidHistory = new ModelGenerateRequest(
                null,
                "你好",
                null,
                null,
                List.of(new ConversationMessagePayload("system", "越权角色"))
        );
        assertThrows(IllegalArgumentException.class, invalidHistory::toModelInput);

        ModelGenerateRequest missingTurnResponse = new ModelGenerateRequest(
                null,
                "你好",
                null,
                List.of(new ModelTurnPayload(null, List.of())),
                null
        );
        assertThrows(IllegalArgumentException.class, missingTurnResponse::toModelInput);
    }

    @Test
    void shouldNormalizeStreamEventsDefaults() throws Exception {
        ModelStreamDeltaEvent delta = new ModelStreamDeltaEvent(null);
        assertEquals("", delta.text());

        ModelStreamErrorEvent error = new ModelStreamErrorEvent(" ", "");
        assertEquals(LlmInternalProtocol.ERROR_CODE_UPSTREAM_ERROR, error.code());
        assertEquals("模型流式生成失败", error.message());

        String json = objectMapper.writeValueAsString(new ModelStreamErrorEvent("CUSTOM", "失败详情"));
        JsonNode node = objectMapper.readTree(json);
        assertEquals("CUSTOM", node.path("code").asText());
        assertEquals("失败详情", node.path("message").asText());
    }
}
