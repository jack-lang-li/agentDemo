package com.example.agent.business;

import com.example.agent.agent.AgentRequest;
import com.example.agent.agent.AgentRunner;
import com.example.agent.agent.DefaultAgentRunner;
import com.example.agent.agent.tool.AgentTool;
import com.example.agent.agent.tool.ToolCallExecutor;
import com.example.agent.agent.tool.model.ToolTraceRecord;
import com.example.agent.business.order.application.OrderQueryService;
import com.example.agent.business.order.tool.OrderTool;
import com.example.agent.business.security.authorization.AuthorizedAgentTool;
import com.example.agent.business.security.authorization.CallerAuthorization;
import com.example.agent.common.core.context.CallerContext;
import com.example.agent.common.core.context.CallerType;
import com.example.agent.llm.api.ModelClient;
import com.example.agent.llm.api.protocol.LlmInternalProtocol;
import com.example.agent.llm.client.RemoteModelCallException;
import com.example.agent.llm.client.RemoteModelClient;
import com.example.agent.llm.client.RemoteModelStreamReader;
import com.example.agent.llm.client.config.LlmClientProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.RequestMatcher;
import org.springframework.test.web.client.ResponseActions;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * 使用模拟 HTTP/SSE 响应验证远程模型内部协议和业务 Agent 循环，不访问真实模型服务。
 * 保留真实业务工具定义、参数校验、权限绑定、多轮工具续接与 outputItems 透传断言。
 */
class AgentRunnerProtocolTest {

    private static final String BASE_URL = "http://llm.test";
    private static final String INTERNAL_TOKEN = "test-internal-token";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private MockRestServiceServer server;
    private OrderTool orderTool;
    private AgentTool boundOrderTool;
    private OrderQueryService orderQueries;
    private final CallerAuthorization authorization = new CallerAuthorization(
            new CallerContext("tenant-test", CallerType.USER, "user-test"), Set.of("order:query"));
    private AgentRunner runner;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();

        orderQueries = mock(OrderQueryService.class);
        orderTool = spy(new OrderTool(orderQueries));
        boundOrderTool = new AuthorizedAgentTool(orderTool, authorization, "order:query");
        when(orderQueries.query(authorization, "10001")).thenReturn(Map.of(
                "found", true, "orderId", "10001", "shippingStatus", "SHIPPED",
                "carrier", "顺丰", "trackingNo", "SF_TEST_10001"));

        LlmClientProperties properties = new LlmClientProperties();
        properties.setBaseUrl(BASE_URL);
        properties.setInternalToken(INTERNAL_TOKEN);

        RestClient restClient = builder.build();
        ModelClient modelClient = new RemoteModelClient(
                properties,
                restClient,
                restClient,
                new RemoteModelStreamReader(objectMapper),
                objectMapper
        );
        runner = new DefaultAgentRunner(modelClient, new ToolCallExecutor(objectMapper));
    }

    @AfterEach
    void verifyRequests() {
        server.verify();
    }

    @Test
    void shouldSendRemoteProtocolPayloadAndReturnAnswerWithoutCallingTools() {
        expectSyncRequest()
                .andExpect(jsonPath("$.message").value("查询订单"))
                .andExpect(jsonPath("$.tools[0].type").value("function"))
                .andExpect(jsonPath("$.tools[0].name").value("query_order"))
                .andExpect(jsonPath("$.tools[0].parameters.type").value("object"))
                .andExpect(jsonPath("$.tools[0].parameters.properties.orderId.type").value("string"))
                .andExpect(jsonPath("$.tools[0].parameters.required[0]").value("orderId"))
                .andExpect(jsonPath("$.tools[0].parameters.additionalProperties").value(false))
                .andRespond(withSuccess(answerResponse("请提供订单编号"), MediaType.APPLICATION_JSON));

        assertThat(chat("查询订单")).isEqualTo("请提供订单编号");
        verify(orderQueries, never()).query(eq(authorization), anyString());
    }

    @Test
    void shouldKeepTurnsOutputItemsAndReturnToolResultsAcrossMultipleRounds() {
        doReturn(Map.of("summary", "订单10001已发货")).when(orderQueries).query(authorization, "10001");
        doReturn(Map.of("summary", "未找到订单10002")).when(orderQueries).query(authorization, "10002");

        ObjectNode firstResponse = toolResponse("call-1", "query_order", "{\"orderId\":\"10001\"}");
        firstResponse.withArray("outputItems").insert(0,
                objectMapper.createObjectNode().put("type", "reasoning").put("id", "reason-1"));

        expectSyncRequest().andRespond(withSuccess(firstResponse.toString(), MediaType.APPLICATION_JSON));
        expectSyncRequest()
                .andExpect(jsonPath("$.message").value("查询两个订单"))
                .andExpect(jsonPath("$.turns.length()").value(1))
                .andExpect(jsonPath("$.turns[0].response.outputItems[0].id").value("reason-1"))
                .andExpect(jsonPath("$.turns[0].response.outputItems[1].type").value("function_call"))
                .andExpect(jsonPath("$.turns[0].toolResults[0].callId").value("call-1"))
                .andExpect(successfulToolOutput(0, 0, "订单10001已发货"))
                .andRespond(withSuccess(
                        toolResponse("call-2", "query_order", "{\"orderId\":\"10002\"}").toString(),
                        MediaType.APPLICATION_JSON
                ));
        expectSyncRequest()
                .andExpect(jsonPath("$.turns.length()").value(2))
                .andExpect(jsonPath("$.turns[0].toolResults[0].callId").value("call-1"))
                .andExpect(jsonPath("$.turns[1].toolResults[0].callId").value("call-2"))
                .andExpect(successfulToolOutput(1, 0, "未找到订单10002"))
                .andRespond(withSuccess(answerResponse("订单查询完成"), MediaType.APPLICATION_JSON));

        assertThat(chat("查询两个订单")).isEqualTo("订单查询完成");
        var ordered = inOrder(orderQueries);
        ordered.verify(orderQueries).query(authorization, "10001");
        ordered.verify(orderQueries).query(authorization, "10002");
        verify(orderQueries, times(2)).query(eq(authorization), anyString());
    }

    @Test
    void shouldExecuteAllToolCallsInOneResponse() {
        doReturn(Map.of("summary", "已发货")).when(orderQueries).query(authorization, "10001");
        doReturn(Map.of("summary", "未找到订单")).when(orderQueries).query(authorization, "10002");

        ObjectNode response = toolResponse("call-1", "query_order", "{\"orderId\":\"10001\"}");
        ObjectNode second = toolResponse("call-2", "query_order", "{\"orderId\":\"10002\"}");
        response.withArray("toolCalls").add(second.path("toolCalls").get(0));
        response.withArray("outputItems").add(second.path("outputItems").get(0));

        expectSyncRequest().andRespond(withSuccess(response.toString(), MediaType.APPLICATION_JSON));
        expectSyncRequest()
                .andExpect(jsonPath("$.turns[0].toolResults.length()").value(2))
                .andExpect(jsonPath("$.turns[0].toolResults[0].callId").value("call-1"))
                .andExpect(successfulToolOutput(0, 0, "已发货"))
                .andExpect(jsonPath("$.turns[0].toolResults[1].callId").value("call-2"))
                .andExpect(successfulToolOutput(0, 1, "未找到订单"))
                .andRespond(withSuccess(answerResponse("查询完成"), MediaType.APPLICATION_JSON));

        assertThat(chat("查询两个订单")).isEqualTo("查询完成");
        verify(orderQueries).query(authorization, "10001");
        verify(orderQueries).query(authorization, "10002");
        verify(orderQueries, times(2)).query(eq(authorization), anyString());
    }

    @Test
    void shouldStreamToolContinuationAndFinalDeltasOverRemoteSseProtocol() {
        String firstRoundSse = "event: completed\n"
                + "data: " + toolResponse("call-1", "query_order", "{\"orderId\":\"10001\"}") + "\n\n";
        String secondRoundSse = "event: delta\n"
                + "data: {\"text\":\"订单 10001 \"}\n\n"
                + "event: delta\n"
                + "data: {\"text\":\"已由顺丰发货\"}\n\n"
                + "event: completed\n"
                + "data: " + answerResponse("订单 10001 已由顺丰发货") + "\n\n";

        expectStreamRequest()
                .andExpect(jsonPath("$.message").value("查订单 10001"))
                .andRespond(withSuccess(firstRoundSse, MediaType.TEXT_EVENT_STREAM));
        expectStreamRequest()
                .andExpect(jsonPath("$.turns.length()").value(1))
                .andExpect(jsonPath("$.turns[0].toolResults[0].callId").value("call-1"))
                .andRespond(withSuccess(secondRoundSse, MediaType.TEXT_EVENT_STREAM));

        List<String> deltas = new ArrayList<>();
        List<String> statuses = new ArrayList<>();
        List<ToolTraceRecord> traces = new ArrayList<>();
        runner.runStream(
                new AgentRequest("查订单 10001", List.of(boundOrderTool)),
                deltas::add,
                statuses::add,
                traces::add
        );

        assertThat(deltas).containsExactly("订单 10001 ", "已由顺丰发货");
        assertThat(statuses).contains("正在执行工具", "工具执行完成，正在继续生成回答");
        assertThat(traces).hasSize(1);
        assertThat(traces.get(0).toolName()).isEqualTo("query_order");
        verify(orderQueries, times(1)).query(authorization, "10001");
    }

    @Test
    void shouldRejectRemoteHttpFailureBeforeExecutingTools() {
        expectSyncRequest().andRespond(withStatus(HttpStatus.BAD_GATEWAY)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body("{\"code\":\"MODEL_UPSTREAM_ERROR\",\"detail\":\"上游模型服务调用失败\"}"));

        assertThatThrownBy(() -> chat("查询订单"))
                .isInstanceOf(RemoteModelCallException.class)
                .hasMessage("上游模型服务调用失败");
        verify(orderQueries, never()).query(eq(authorization), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void shouldRejectBlankFinalAnswer(String answer) {
        expectSyncRequest().andRespond(withSuccess(answerResponse(answer), MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> chat("查询订单"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未返回有效回答");
        verify(orderQueries, never()).query(eq(authorization), anyString());
    }

    @Test
    void shouldRejectUnsupportedTool() {
        expectSyncRequest().andRespond(withSuccess(
                toolResponse("call-1", "unknown_tool", "{}").toString(),
                MediaType.APPLICATION_JSON
        ));

        assertThatThrownBy(() -> chat("查询订单"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不支持的工具");
        verify(orderQueries, never()).query(eq(authorization), anyString());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "   ")
    void shouldRejectMissingCallId(String callId) {
        expectSyncRequest().andRespond(withSuccess(
                toolResponse(callId, "query_order", "{\"orderId\":\"10001\"}").toString(),
                MediaType.APPLICATION_JSON
        ));

        assertThatThrownBy(() -> chat("查询订单"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("缺少call_id");
        verify(orderQueries, never()).query(eq(authorization), anyString());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"not-json", "null", "[]"})
    void shouldRejectInvalidToolArgumentStructure(String arguments) {
        expectSyncRequest().andRespond(withSuccess(
                toolResponse("call-1", "query_order", arguments).toString(),
                MediaType.APPLICATION_JSON
        ));

        assertThatThrownBy(() -> chat("查询订单")).isInstanceOf(IllegalArgumentException.class);
        verify(orderQueries, never()).query(eq(authorization), anyString());
    }

    @Test
    void shouldContinueAfterArgumentErrorAndReturnAnswer() {
        expectSyncRequest().andRespond(withSuccess(
                toolResponse("bad-call", "query_order", "{\"orderId\":10001}").toString(),
                MediaType.APPLICATION_JSON
        ));

        expectSyncRequest()
                .andExpect(jsonPath("$.turns.length()").value(1))
                .andExpect(jsonPath("$.turns[0].toolResults[0].callId").value("bad-call"))
                .andExpect(request -> {
                    JsonNode body = objectMapper.readTree(((MockClientHttpRequest) request).getBodyAsString());
                    JsonNode failure = objectMapper.readTree(
                            body.path("turns").path(0).path("toolResults").path(0).path("output").asText()
                    );
                    assertThat(failure.path("status").asText()).isEqualTo("ERROR");
                    assertThat(failure.path("data").isNull()).isTrue();
                    assertThat(failure.path("error").path("code").asText()).isEqualTo("INVALID_ARGUMENTS");
                    assertThat(failure.path("error").path("message").asText())
                            .isEqualTo("orderId必须是非空字符串");
                    verify(orderQueries, never()).query(eq(authorization), anyString());
                })
                .andRespond(withSuccess(
                        toolResponse("corrected-call", "query_order", "{\"orderId\":\"10001\"}").toString(),
                        MediaType.APPLICATION_JSON
                ));

        expectSyncRequest()
                .andExpect(jsonPath("$.turns.length()").value(2))
                .andExpect(jsonPath("$.turns[0].toolResults[0].callId").value("bad-call"))
                .andExpect(jsonPath("$.turns[1].toolResults[0].callId").value("corrected-call"))
                .andExpect(request -> {
                    JsonNode body = objectMapper.readTree(((MockClientHttpRequest) request).getBodyAsString());
                    JsonNode failure = objectMapper.readTree(
                            body.path("turns").path(0).path("toolResults").path(0).path("output").asText()
                    );
                    JsonNode success = objectMapper.readTree(
                            body.path("turns").path(1).path("toolResults").path(0).path("output").asText()
                    );
                    assertThat(failure.path("status").asText()).isEqualTo("ERROR");
                    assertThat(success.path("status").asText()).isEqualTo("SUCCESS");
                    assertThat(success.path("error").isNull()).isTrue();
                    assertThat(success.path("data").path("found").asBoolean()).isTrue();
                    assertThat(success.path("data").path("orderId").asText()).isEqualTo("10001");
                })
                .andRespond(withSuccess(answerResponse("订单10001已发货"), MediaType.APPLICATION_JSON));

        assertThat(chat("查询订单10001的状态")).isEqualTo("订单10001已发货");
        verify(orderQueries, times(1)).query(authorization, "10001");
        verify(orderQueries, times(1)).query(eq(authorization), anyString());
    }

    @Test
    void shouldStopAtRoundLimitWhenModelRepeatsInvalidArguments() {
        expectSyncRequest().andRespond(withSuccess(
                toolResponse("bad-1", "query_order", "{}").toString(), MediaType.APPLICATION_JSON
        ));
        expectSyncRequest()
                .andExpect(jsonPath("$.turns[0].toolResults[0].callId").value("bad-1"))
                .andRespond(withSuccess(
                        toolResponse("bad-2", "query_order", "{}").toString(), MediaType.APPLICATION_JSON
                ));

        assertThatThrownBy(() -> runner.run(new AgentRequest(null, "查询订单", List.of(boundOrderTool), 2)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("轮数上限");
        verify(orderTool, times(1)).execute(any(JsonNode.class), eq(authorization));
        verify(orderQueries, never()).query(eq(authorization), anyString());
    }

    @Test
    void shouldStopAtFiveRoundsWithoutExecutingLastRoundTools() {
        doReturn(Map.of("summary", "已发货")).when(orderQueries).query(authorization, "10001");
        for (int round = 1; round <= 5; round++) {
            expectSyncRequest().andRespond(withSuccess(
                    toolResponse("call-" + round, "query_order", "{\"orderId\":\"10001\"}").toString(),
                    MediaType.APPLICATION_JSON
            ));
        }

        assertThatThrownBy(() -> chat("查询订单"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("达到模型调用轮数上限");
        verify(orderQueries, times(4)).query(authorization, "10001");
        verify(orderQueries, times(4)).query(eq(authorization), anyString());
    }

    @Test
    void shouldAcceptFinalAnswerOnFifthRound() {
        doReturn(Map.of("summary", "已发货")).when(orderQueries).query(authorization, "10001");
        for (int round = 1; round < 5; round++) {
            expectSyncRequest().andRespond(withSuccess(
                    toolResponse("call-" + round, "query_order", "{\"orderId\":\"10001\"}").toString(),
                    MediaType.APPLICATION_JSON
            ));
        }
        expectSyncRequest().andRespond(withSuccess(answerResponse("最终回答"), MediaType.APPLICATION_JSON));

        assertThat(chat("查询订单")).isEqualTo("最终回答");
        verify(orderQueries, times(4)).query(authorization, "10001");
        verify(orderQueries, times(4)).query(eq(authorization), anyString());
    }

    private String chat(String message) {
        return runner.run(new AgentRequest(message, List.of(boundOrderTool)));
    }

    private ResponseActions expectSyncRequest() {
        return server.expect(requestTo(BASE_URL + LlmInternalProtocol.PATH_GENERATE))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(LlmInternalProtocol.HEADER_INTERNAL_TOKEN, INTERNAL_TOKEN))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));
    }

    private ResponseActions expectStreamRequest() {
        return server.expect(requestTo(BASE_URL + LlmInternalProtocol.PATH_GENERATE_STREAM))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(LlmInternalProtocol.HEADER_INTERNAL_TOKEN, INTERNAL_TOKEN))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));
    }

    private RequestMatcher successfulToolOutput(int turnIndex, int resultIndex, String summary) {
        return request -> {
            JsonNode body = objectMapper.readTree(((MockClientHttpRequest) request).getBodyAsString());
            JsonNode item = body.path("turns").path(turnIndex).path("toolResults").path(resultIndex);
            assertThat(item.path("output").isTextual()).isTrue();
            JsonNode actual = objectMapper.readTree(item.path("output").asText());
            ObjectNode expected = objectMapper.createObjectNode().put("status", "SUCCESS");
            expected.set("data", objectMapper.valueToTree(Map.of("summary", summary)));
            expected.putNull("error");
            assertThat(actual).isEqualTo(expected);
        };
    }

    private ObjectNode toolResponse(String callId, String name, String arguments) {
        ObjectNode response = objectMapper.createObjectNode().put("text", "");
        ObjectNode call = response.putArray("toolCalls").addObject();
        if (callId == null) {
            call.putNull("callId");
        } else {
            call.put("callId", callId);
        }
        call.put("name", name);
        if (arguments == null) {
            call.putNull("arguments");
        } else {
            call.put("arguments", arguments);
        }
        ObjectNode rawItem = response.putArray("outputItems").addObject()
                .put("type", "function_call")
                .put("name", name);
        if (callId != null) {
            rawItem.put("call_id", callId);
        }
        if (arguments != null) {
            rawItem.put("arguments", arguments);
        }
        return response;
    }

    private String answerResponse(String answer) {
        ObjectNode response = objectMapper.createObjectNode().put("text", answer);
        response.putArray("toolCalls");
        response.putArray("outputItems").addObject()
                .put("type", "message")
                .putArray("content").addObject()
                .put("type", "output_text")
                .put("text", answer);
        return response.toString();
    }
}
