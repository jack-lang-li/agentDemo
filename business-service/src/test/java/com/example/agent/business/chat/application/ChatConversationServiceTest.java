package com.example.agent.business.chat.application;

import com.example.agent.agent.tool.model.ToolTraceRecord;
import com.example.agent.business.chat.adapter.persistence.mapper.ChatConversationMapper;
import com.example.agent.business.chat.adapter.persistence.mapper.ChatMessageMapper;
import com.example.agent.business.chat.adapter.persistence.model.ChatConversationRow;
import com.example.agent.business.chat.adapter.persistence.model.ChatMessageRow;
import com.example.agent.business.chat.adapter.persistence.model.ChatToolTraceRow;
import com.example.agent.business.chat.application.model.ChatConversationDetail;
import com.example.agent.business.chat.application.model.ChatConversationSummary;
import com.example.agent.business.chat.application.model.PreparedChatTurn;
import com.example.agent.business.chat.config.ChatHistoryProperties;
import com.example.agent.business.chat.execution.ChatExecutorCodes;
import com.example.agent.business.tenant.context.TenantScope;
import com.example.agent.common.core.context.CallerContext;
import com.example.agent.common.core.context.CallerType;
import com.example.agent.llm.api.model.ConversationMessage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.access.AccessDeniedException;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 验证多轮聊天会话服务的租户与本人防越权、历史顺序翻转、失败隔离及工具轨迹落库。
 */
class ChatConversationServiceTest {

    private final ChatConversationMapper conversationMapper = mock(ChatConversationMapper.class);
    private final ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
    private final ChatHistoryProperties properties = new ChatHistoryProperties();
    private final ChatConversationService service =
            new ChatConversationService(conversationMapper, messageMapper, properties);

    private final CallerContext alice = new CallerContext("tenant-a", CallerType.USER, "user-alice");

    @Test
    void shouldAutoCreateConversationAndWriteFirstUserMessageWhenConversationIdIsAbsent() {
        when(messageMapper.findMaxSeqNo(any())).thenReturn(0);

        PreparedChatTurn prepared;
        try (TenantScope ignored = TenantScope.open("tenant-a")) {
            prepared = service.prepareTurn(
                    alice,
                    ChatExecutorCodes.LOCAL_AGENT,
                    null,
                    "帮我查询一下我的订单 10001 目前是否已经发货并且看看物流状态"
            );
        }

        assertThat(prepared.conversationId()).isNotBlank();
        assertThat(prepared.history()).isEmpty();

        ArgumentCaptor<ChatConversationRow> convCaptor = ArgumentCaptor.forClass(ChatConversationRow.class);
        verify(conversationMapper).insertConversation(convCaptor.capture());
        assertThat(convCaptor.getValue().getOwnerUserId()).isEqualTo("user-alice");
        assertThat(convCaptor.getValue().getChannelCode()).isEqualTo(ChatExecutorCodes.LOCAL_AGENT);
        assertThat(convCaptor.getValue().getTitle()).hasSize(30);

        ArgumentCaptor<ChatMessageRow> msgCaptor = ArgumentCaptor.forClass(ChatMessageRow.class);
        verify(messageMapper).insertMessage(msgCaptor.capture());
        assertThat(msgCaptor.getValue().getSeqNo()).isEqualTo(1);
        assertThat(msgCaptor.getValue().getRole()).isEqualTo("USER");
        assertThat(msgCaptor.getValue().getStatus()).isEqualTo("COMPLETED");
    }

    @Test
    void shouldLoadRecentCompletedHistoryInChronologicalOrderBeforeSavingCurrentMessage() {
        ChatConversationRow existing = conversationRow("conv-1", "user-alice", ChatExecutorCodes.LOCAL_AGENT);
        when(conversationMapper.findOwnedConversation("user-alice", "conv-1")).thenReturn(existing);
        // Mapper 返回按 seq_no 倒序的最近历史。
        when(messageMapper.findRecentCompletedMessages("user-alice", "conv-1", 20)).thenReturn(List.of(
                messageRow("m2", "conv-1", 2, "ASSISTANT", "订单 10001 已发货，运单号 SF001", "COMPLETED"),
                messageRow("m1", "conv-1", 1, "USER", "帮我查订单 10001", "COMPLETED")
        ));
        when(messageMapper.findMaxSeqNo("conv-1")).thenReturn(2);

        PreparedChatTurn prepared;
        try (TenantScope ignored = TenantScope.open("tenant-a")) {
            prepared = service.prepareTurn(
                    alice, ChatExecutorCodes.LOCAL_AGENT, "conv-1", "那它的物流到哪了？"
            );
        }

        assertThat(prepared.conversationId()).isEqualTo("conv-1");
        assertThat(prepared.history()).containsExactly(
                ConversationMessage.user("帮我查订单 10001"),
                ConversationMessage.assistant("订单 10001 已发货，运单号 SF001")
        );

        ArgumentCaptor<ChatMessageRow> msgCaptor = ArgumentCaptor.forClass(ChatMessageRow.class);
        verify(messageMapper).insertMessage(msgCaptor.capture());
        assertThat(msgCaptor.getValue().getSeqNo()).isEqualTo(3);
        assertThat(msgCaptor.getValue().getContent()).isEqualTo("那它的物流到哪了？");
    }

    @Test
    void shouldThrowNotFoundWhenConversationIsMissingUnownedOrDifferentChannel() {
        when(conversationMapper.findOwnedConversation("user-alice", "foreign-conv")).thenReturn(null);
        ChatConversationRow difyConv = conversationRow("dify-conv", "user-alice", ChatExecutorCodes.DIFY_WORKFLOW);
        when(conversationMapper.findOwnedConversation("user-alice", "dify-conv")).thenReturn(difyConv);

        try (TenantScope ignored = TenantScope.open("tenant-a")) {
            assertThatThrownBy(() -> service.prepareTurn(
                    alice, ChatExecutorCodes.LOCAL_AGENT, "foreign-conv", "你好"))
                    .isInstanceOf(ConversationNotFoundException.class);
            assertThatThrownBy(() -> service.prepareTurn(
                    alice, ChatExecutorCodes.LOCAL_AGENT, "dify-conv", "你好"))
                    .isInstanceOf(ConversationNotFoundException.class);
            assertThatThrownBy(() -> service.getOwnedConversationDetail(alice, "foreign-conv"))
                    .isInstanceOf(ConversationNotFoundException.class);
        }

        verifyNoInteractions(messageMapper);
    }

    @Test
    void shouldPersistAssistantMessageAndToolTracesForCompletedAndFailedTurns() {
        when(messageMapper.findMaxSeqNo("conv-1")).thenReturn(1, 2);
        ToolTraceRecord trace = new ToolTraceRecord(
                "call-1", "query_order", "{\"orderId\":\"10001\"}",
                "{\"status\":\"SUCCESS\"}", "SUCCESS", 18L
        );

        try (TenantScope ignored = TenantScope.open("tenant-a")) {
            service.completeTurn(alice, "conv-1", "订单已发货", List.of(trace));
            service.failTurn(alice, "conv-1", List.of(trace));
        }

        ArgumentCaptor<ChatMessageRow> msgCaptor = ArgumentCaptor.forClass(ChatMessageRow.class);
        verify(messageMapper, org.mockito.Mockito.times(2)).insertMessage(msgCaptor.capture());
        assertThat(msgCaptor.getAllValues().get(0).getStatus()).isEqualTo("COMPLETED");
        assertThat(msgCaptor.getAllValues().get(0).getContent()).isEqualTo("订单已发货");
        assertThat(msgCaptor.getAllValues().get(1).getStatus()).isEqualTo("FAILED");

        ArgumentCaptor<ChatToolTraceRow> traceCaptor = ArgumentCaptor.forClass(ChatToolTraceRow.class);
        verify(messageMapper, org.mockito.Mockito.times(2)).insertToolTrace(traceCaptor.capture());
        assertThat(traceCaptor.getAllValues().get(0).getAssistantMessageId())
                .isEqualTo(msgCaptor.getAllValues().get(0).getMessageId());
        assertThat(traceCaptor.getAllValues().get(1).getAssistantMessageId())
                .isEqualTo(msgCaptor.getAllValues().get(1).getMessageId());
    }

    @Test
    void shouldGroupToolTracesUnderCorrespondingAssistantMessagesInDetailView() {
        ChatConversationRow conv = conversationRow("conv-1", "user-alice", ChatExecutorCodes.LOCAL_AGENT);
        when(conversationMapper.findOwnedConversation("user-alice", "conv-1")).thenReturn(conv);
        when(messageMapper.findOwnedMessages("user-alice", "conv-1")).thenReturn(List.of(
                messageRow("m1", "conv-1", 1, "USER", "查订单 10001", "COMPLETED"),
                messageRow("m2", "conv-1", 2, "ASSISTANT", "已发货", "COMPLETED")
        ));
        ChatToolTraceRow trace = new ChatToolTraceRow();
        trace.setTraceId("t1");
        trace.setConversationId("conv-1");
        trace.setAssistantMessageId("m2");
        trace.setCallId("call-1");
        trace.setToolName("query_order");
        trace.setArgumentsJson("{\"orderId\":\"10001\"}");
        trace.setResultJson("{\"status\":\"SUCCESS\"}");
        trace.setStatus("SUCCESS");
        trace.setDurationMs(15L);
        trace.setCreatedAt(LocalDateTime.now());
        when(messageMapper.findOwnedToolTraces("user-alice", "conv-1")).thenReturn(List.of(trace));

        ChatConversationDetail detail;
        try (TenantScope ignored = TenantScope.open("tenant-a")) {
            detail = service.getOwnedConversationDetail(alice, "conv-1");
        }

        assertThat(detail.conversation().conversationId()).isEqualTo("conv-1");
        assertThat(detail.messages()).hasSize(2);
        assertThat(detail.messages().get(0).toolTraces()).isEmpty();
        assertThat(detail.messages().get(1).toolTraces()).hasSize(1);
        assertThat(detail.messages().get(1).toolTraces().get(0).toolName()).isEqualTo("query_order");
    }

    @Test
    void shouldClampListLimitAndRejectMissingTenantOrApplicationCaller() {
        when(conversationMapper.listOwnedConversations(eq("user-alice"), eq(50))).thenReturn(List.of());
        when(conversationMapper.listOwnedConversations(eq("user-alice"), eq(20))).thenReturn(List.of());

        try (TenantScope ignored = TenantScope.open("tenant-a")) {
            List<ChatConversationSummary> clamped = service.listOwnedConversations(alice, 999);
            List<ChatConversationSummary> defaulted = service.listOwnedConversations(alice, 0);
            assertThat(clamped).isEmpty();
            assertThat(defaulted).isEmpty();
        }
        verify(conversationMapper).listOwnedConversations("user-alice", 50);
        verify(conversationMapper).listOwnedConversations("user-alice", 20);

        // 缺少或错配租户作用域时拒绝访问。
        assertThatThrownBy(() -> service.listOwnedConversations(alice, 10))
                .isInstanceOf(IllegalStateException.class);
        try (TenantScope ignored = TenantScope.open("tenant-b")) {
            assertThatThrownBy(() -> service.listOwnedConversations(alice, 10))
                    .isInstanceOf(IllegalStateException.class);
        }

        CallerContext appCaller = new CallerContext("tenant-a", CallerType.APPLICATION, "app-1");
        try (TenantScope ignored = TenantScope.open("tenant-a")) {
            assertThatThrownBy(() -> service.listOwnedConversations(appCaller, 10))
                    .isInstanceOf(AccessDeniedException.class);
        }
    }

    private static ChatConversationRow conversationRow(String id, String owner, String channel) {
        ChatConversationRow row = new ChatConversationRow();
        row.setConversationId(id);
        row.setOwnerUserId(owner);
        row.setChannelCode(channel);
        row.setTitle("测试会话");
        row.setLastMessageAt(LocalDateTime.now());
        row.setCreatedAt(LocalDateTime.now());
        return row;
    }

    private static ChatMessageRow messageRow(
            String id, String convId, int seq, String role, String content, String status) {

        ChatMessageRow row = new ChatMessageRow();
        row.setMessageId(id);
        row.setConversationId(convId);
        row.setSeqNo(seq);
        row.setRole(role);
        row.setContent(content);
        row.setStatus(status);
        row.setCreatedAt(LocalDateTime.now());
        return row;
    }
}
