package com.example.agent.business.chat.web;

import com.example.agent.agent.tool.model.ToolTraceRecord;
import com.example.agent.business.chat.application.ChatConversationService;
import com.example.agent.business.chat.application.ChatService;
import com.example.agent.business.chat.application.model.ChatCommand;
import com.example.agent.business.chat.application.model.PreparedChatTurn;
import com.example.agent.business.chat.dto.ChatRequest;
import com.example.agent.business.chat.dto.ChatResponse;
import com.example.agent.business.chat.execution.ChatExecutorCodes;
import com.example.agent.business.identity.api.CurrentCallerProvider;
import com.example.agent.business.security.authorization.CallerAuthorization;
import com.example.agent.common.web.sse.SseWriter;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * HTTP 入口只负责接收请求、触发参数校验、准备会话上下文和返回结果；业务流程交给 Service。
 */
@RestController
@RequestMapping("/api/chat")
@RequiredArgsConstructor
public class ChatController {

    public static final String HEADER_CONVERSATION_ID = "X-Conversation-Id";

    private static final Logger logger = LoggerFactory.getLogger(ChatController.class);

    private final ChatService chatService;
    private final ObjectMapper objectMapper;
    private final CurrentCallerProvider currentCallerProvider;
    private final ChatConversationService chatConversationService;

    @PostMapping(
            value = "/chat",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE
    )
    public ResponseEntity<StreamingResponseBody> chat(
            @Valid @RequestBody ChatRequest request) {

        // 在请求线程完成身份快照、会话归属校验、历史加载与用户消息落库。
        ChatCommand command = prepareCommand(request, ChatExecutorCodes.LOCAL_AGENT);
        StreamingResponseBody body = outputStream -> streamAndPersist(command, outputStream);

        return ResponseEntity.ok()
                .contentType(new MediaType(
                        "text",
                        "event-stream",
                        StandardCharsets.UTF_8
                ))
                .header(HttpHeaders.CACHE_CONTROL, "no-cache, no-transform")
                .header("X-Accel-Buffering", "no")
                .header(HEADER_CONVERSATION_ID, command.conversationId())
                .body(body);
    }

    @PostMapping("/dify")
    public ResponseEntity<ChatResponse> chatByDify(
            @Valid @RequestBody ChatRequest request) {

        ChatCommand command = prepareCommand(request, ChatExecutorCodes.DIFY_WORKFLOW);
        try {
            ChatResponse response = chatService.chat(ChatExecutorCodes.DIFY_WORKFLOW, command);
            chatConversationService.completeTurn(
                    command.caller(),
                    command.conversationId(),
                    response.getAnswer(),
                    List.of()
            );
            return ResponseEntity.ok()
                    .header(HEADER_CONVERSATION_ID, command.conversationId())
                    .body(response);
        } catch (RuntimeException exception) {
            recordFailureSafely(command, List.of());
            throw exception;
        }
    }

    /** 在请求线程内取可信授权快照，并同步准备会话与多轮历史。 */
    private ChatCommand prepareCommand(ChatRequest request, String channelCode) {
        CallerAuthorization authorization =
                currentCallerProvider.requireCurrentAuthorization();
        PreparedChatTurn prepared = chatConversationService.prepareTurn(
                authorization.caller(),
                channelCode,
                request.getConversationId(),
                request.getMessage()
        );
        return new ChatCommand(
                request.getMessage(),
                authorization,
                prepared.conversationId(),
                prepared.history()
        );
    }

    /** 在 SSE 异步线程内执行流式输出，并在成功或失败时落库助手消息与工具轨迹。 */
    private void streamAndPersist(ChatCommand command, OutputStream outputStream) throws IOException {
        SseWriter writer = new SseWriter(outputStream, objectMapper);
        StringBuilder answerBuffer = new StringBuilder();
        List<ToolTraceRecord> traces = new ArrayList<>();

        try {
            writer.send("status", Map.of("message", "请求已接收"));

            chatService.chatStream(
                    ChatExecutorCodes.LOCAL_AGENT,
                    command,
                    text -> {
                        answerBuffer.append(text);
                        writer.send("delta", Map.of("text", text));
                    },
                    message -> writer.send("status", Map.of("message", message)),
                    traces::add
            );

            chatConversationService.completeTurn(
                    command.caller(),
                    command.conversationId(),
                    answerBuffer.toString(),
                    traces
            );

            // 整个 Agent 循环及落库成功结束后，才发 done。
            writer.send("done", Map.of());

        } catch (UncheckedIOException exception) {
            logger.debug("流式连接已断开或写入失败");
            recordFailureSafely(command, traces);
            throw exception.getCause();

        } catch (Exception exception) {
            logger.error("流式 Agent 执行失败", exception);
            recordFailureSafely(command, traces);
            try {
                writer.send("error", Map.of("message", "本次生成失败，请稍后重试"));
            } catch (UncheckedIOException writeException) {
                throw writeException.getCause();
            }
        }
    }

    /** 失败落库仅作审计兜底，绝不覆盖原始业务异常或中断 SSE 错误事件发送。 */
    private void recordFailureSafely(ChatCommand command, List<ToolTraceRecord> traces) {
        try {
            chatConversationService.failTurn(
                    command.caller(),
                    command.conversationId(),
                    traces
            );
        } catch (Exception persistenceException) {
            logger.error("记录失败聊天轮次时发生异常", persistenceException);
        }
    }
}