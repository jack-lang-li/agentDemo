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
import com.example.agent.business.tenant.context.TenantContext;
import com.example.agent.common.core.context.CallerContext;
import com.example.agent.common.core.context.CallerType;
import com.example.agent.llm.api.model.ConversationMessage;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 多轮聊天会话、消息与工具调用轨迹应用服务。
 *
 * 所有读写操作均校验 USER 主体与当前租户作用域一致，并限定本人归属。
 */
@Service
public class ChatConversationService {

    private static final String ROLE_USER = "USER";
    private static final String ROLE_ASSISTANT = "ASSISTANT";
    private static final String STATUS_COMPLETED = "COMPLETED";
    private static final String STATUS_FAILED = "FAILED";
    private static final String DEFAULT_TITLE = "新对话";
    private static final String FAILED_ASSISTANT_PLACEHOLDER = "本次生成失败";
    private static final int MAX_AUTO_TITLE_LENGTH = 30;
    private static final int MAX_TITLE_LENGTH = 100;
    private static final int MAX_LIST_LIMIT = 50;

    private final ChatConversationMapper conversationMapper;
    private final ChatMessageMapper messageMapper;
    private final ChatHistoryProperties historyProperties;

    public ChatConversationService(
            ChatConversationMapper conversationMapper,
            ChatMessageMapper messageMapper,
            ChatHistoryProperties historyProperties) {

        this.conversationMapper = Objects.requireNonNull(conversationMapper, "conversationMapper 不能为空");
        this.messageMapper = Objects.requireNonNull(messageMapper, "messageMapper 不能为空");
        this.historyProperties = Objects.requireNonNull(historyProperties, "historyProperties 不能为空");
    }

    /** 显式新建一条属于当前用户的聊天会话。 */
    @Transactional
    public ChatConversationSummary createConversation(
            CallerContext caller, String channelCode, String title) {

        String ownerUserId = requireOwnedUser(caller);
        validateChannelCode(channelCode);
        String resolvedTitle = normalizeTitle(title, DEFAULT_TITLE, MAX_TITLE_LENGTH);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

        ChatConversationRow row = new ChatConversationRow();
        row.setConversationId(UUID.randomUUID().toString());
        row.setOwnerUserId(ownerUserId);
        row.setChannelCode(channelCode);
        row.setTitle(resolvedTitle);
        row.setLastMessageAt(now);
        row.setCreatedAt(now);

        conversationMapper.insertConversation(row);
        return toSummary(row);
    }

    /** 按最近活跃时间倒序列出当前用户的历史会话。 */
    @Transactional(readOnly = true)
    public List<ChatConversationSummary> listOwnedConversations(CallerContext caller, int limit) {
        String ownerUserId = requireOwnedUser(caller);
        int safeLimit = limit <= 0 ? 20 : Math.min(limit, MAX_LIST_LIMIT);

        List<ChatConversationRow> rows =
                conversationMapper.listOwnedConversations(ownerUserId, safeLimit);
        List<ChatConversationSummary> result = new ArrayList<>();
        if (rows == null) {
            return result;
        }

        for (ChatConversationRow row : rows) {
            result.add(toSummary(row));
        }
        return result;
    }

    /** 查询本人指定会话的全部消息及关联工具调用轨迹；非本人或不存在统一抛 404 异常。 */
    @Transactional(readOnly = true)
    public ChatConversationDetail getOwnedConversationDetail(
            CallerContext caller, String conversationId) {

        String ownerUserId = requireOwnedUser(caller);
        ChatConversationRow conversation =
                requireOwnedConversation(ownerUserId, conversationId);

        List<ChatMessageRow> messageRows =
                messageMapper.findOwnedMessages(ownerUserId, conversationId);
        List<ChatToolTraceRow> traceRows =
                messageMapper.findOwnedToolTraces(ownerUserId, conversationId);

        Map<String, List<ChatConversationDetail.ToolTraceItem>> tracesByMessage =
                groupTracesByMessage(traceRows);
        List<ChatConversationDetail.MessageItem> items = new ArrayList<>();
        if (messageRows != null) {
            for (ChatMessageRow row : messageRows) {
                List<ChatConversationDetail.ToolTraceItem> traces =
                        tracesByMessage.getOrDefault(row.getMessageId(), List.of());
                items.add(new ChatConversationDetail.MessageItem(
                        row.getMessageId(),
                        row.getSeqNo(),
                        row.getRole(),
                        row.getContent(),
                        row.getStatus(),
                        row.getCreatedAt(),
                        traces
                ));
            }
        }

        return new ChatConversationDetail(toSummary(conversation), items);
    }

    /**
     * 准备一轮对话：校验或自动创建会话，先加载最近已完成历史，再落库本轮用户消息。
     */
    @Transactional
    public PreparedChatTurn prepareTurn(
            CallerContext caller,
            String channelCode,
            String conversationId,
            String userMessage) {

        String ownerUserId = requireOwnedUser(caller);
        validateChannelCode(channelCode);
        if (userMessage == null || userMessage.isBlank()) {
            throw new IllegalArgumentException("userMessage 不能为空");
        }

        String resolvedConversationId;
        List<ConversationMessage> history;
        if (conversationId == null || conversationId.isBlank()) {
            String autoTitle = normalizeTitle(userMessage, DEFAULT_TITLE, MAX_AUTO_TITLE_LENGTH);
            resolvedConversationId = createConversation(caller, channelCode, autoTitle).conversationId();
            history = List.of();
        } else {
            ChatConversationRow existing = requireOwnedConversation(ownerUserId, conversationId);
            if (!channelCode.equals(existing.getChannelCode())) {
                throw new ConversationNotFoundException(conversationId);
            }
            resolvedConversationId = existing.getConversationId();
            history = loadRecentHistory(ownerUserId, resolvedConversationId);
        }

        insertMessageRow(resolvedConversationId, ROLE_USER, userMessage, STATUS_COMPLETED);
        conversationMapper.updateLastMessageAt(
                ownerUserId, resolvedConversationId, LocalDateTime.now(ZoneOffset.UTC)
        );
        return new PreparedChatTurn(resolvedConversationId, history);
    }

    /** 记录成功完成的助手回答与本次全部工具调用轨迹。 */
    @Transactional
    public void completeTurn(
            CallerContext caller,
            String conversationId,
            String assistantContent,
            List<ToolTraceRecord> traces) {

        String ownerUserId = requireOwnedUser(caller);
        String messageId = insertMessageRow(
                conversationId, ROLE_ASSISTANT, assistantContent, STATUS_COMPLETED
        );
        insertToolTraces(conversationId, messageId, traces);
        conversationMapper.updateLastMessageAt(
                ownerUserId, conversationId, LocalDateTime.now(ZoneOffset.UTC)
        );
    }

    /** 记录失败轮次的占位助手消息与已执行的工具审计轨迹（失败消息不进入下轮记忆）。 */
    @Transactional
    public void failTurn(
            CallerContext caller,
            String conversationId,
            List<ToolTraceRecord> traces) {

        String ownerUserId = requireOwnedUser(caller);
        String messageId = insertMessageRow(
                conversationId, ROLE_ASSISTANT, FAILED_ASSISTANT_PLACEHOLDER, STATUS_FAILED
        );
        insertToolTraces(conversationId, messageId, traces);
        conversationMapper.updateLastMessageAt(
                ownerUserId, conversationId, LocalDateTime.now(ZoneOffset.UTC)
        );
    }

    private String requireOwnedUser(CallerContext caller) {
        Objects.requireNonNull(caller, "caller 不能为空");
        if (caller.callerType() != CallerType.USER) {
            throw new AccessDeniedException("聊天会话仅支持用户主体");
        }
        TenantContext.requireTenant(caller.tenantId());
        return caller.callerId();
    }

    private ChatConversationRow requireOwnedConversation(
            String ownerUserId, String conversationId) {

        if (conversationId == null || conversationId.isBlank()) {
            throw new ConversationNotFoundException("");
        }
        ChatConversationRow row =
                conversationMapper.findOwnedConversation(ownerUserId, conversationId);
        if (row == null) {
            throw new ConversationNotFoundException(conversationId);
        }
        return row;
    }

    private List<ConversationMessage> loadRecentHistory(
            String ownerUserId, String conversationId) {

        int maxMessages = historyProperties.getMaxMessages();
        if (maxMessages <= 0) {
            return List.of();
        }

        List<ChatMessageRow> recentDesc = messageMapper.findRecentCompletedMessages(
                ownerUserId, conversationId, maxMessages
        );
        if (recentDesc == null || recentDesc.isEmpty()) {
            return List.of();
        }

        // SQL 按倒序截断最近 N 条，此处翻转为时间正序喂给模型。
        List<ChatMessageRow> ordered = new ArrayList<>(recentDesc);
        Collections.reverse(ordered);

        List<ConversationMessage> history = new ArrayList<>();
        for (ChatMessageRow row : ordered) {
            if (ROLE_USER.equals(row.getRole())) {
                history.add(ConversationMessage.user(row.getContent()));
            } else if (ROLE_ASSISTANT.equals(row.getRole())) {
                history.add(ConversationMessage.assistant(row.getContent()));
            }
        }
        return history;
    }

    private String insertMessageRow(
            String conversationId, String role, String content, String status) {

        int nextSeq = messageMapper.findMaxSeqNo(conversationId) + 1;
        String messageId = UUID.randomUUID().toString();

        ChatMessageRow row = new ChatMessageRow();
        row.setMessageId(messageId);
        row.setConversationId(conversationId);
        row.setSeqNo(nextSeq);
        row.setRole(role);
        row.setContent(content);
        row.setStatus(status);
        messageMapper.insertMessage(row);
        return messageId;
    }

    private void insertToolTraces(
            String conversationId, String assistantMessageId, List<ToolTraceRecord> traces) {

        if (traces == null || traces.isEmpty()) {
            return;
        }
        for (ToolTraceRecord trace : traces) {
            ChatToolTraceRow row = new ChatToolTraceRow();
            row.setTraceId(UUID.randomUUID().toString());
            row.setConversationId(conversationId);
            row.setAssistantMessageId(assistantMessageId);
            row.setCallId(trace.callId());
            row.setToolName(trace.toolName());
            row.setArgumentsJson(trace.argumentsJson());
            row.setResultJson(trace.resultJson());
            row.setStatus(trace.status());
            row.setDurationMs(trace.durationMs());
            messageMapper.insertToolTrace(row);
        }
    }

    private Map<String, List<ChatConversationDetail.ToolTraceItem>> groupTracesByMessage(
            List<ChatToolTraceRow> traceRows) {

        Map<String, List<ChatConversationDetail.ToolTraceItem>> grouped = new LinkedHashMap<>();
        if (traceRows == null) {
            return grouped;
        }

        for (ChatToolTraceRow row : traceRows) {
            String messageId = row.getAssistantMessageId();
            List<ChatConversationDetail.ToolTraceItem> list = grouped.get(messageId);
            if (list == null) {
                list = new ArrayList<>();
                grouped.put(messageId, list);
            }
            list.add(new ChatConversationDetail.ToolTraceItem(
                    row.getTraceId(),
                    row.getCallId(),
                    row.getToolName(),
                    row.getArgumentsJson(),
                    row.getResultJson(),
                    row.getStatus(),
                    row.getDurationMs(),
                    row.getCreatedAt()
            ));
        }
        return grouped;
    }

    private static void validateChannelCode(String channelCode) {
        boolean valid = ChatExecutorCodes.LOCAL_AGENT.equals(channelCode)
                || ChatExecutorCodes.DIFY_WORKFLOW.equals(channelCode);
        if (!valid) {
            throw new IllegalArgumentException("不支持的聊天通道编码：" + channelCode);
        }
    }

    private static String normalizeTitle(String raw, String fallback, int maxLength) {
        if (raw == null) {
            return fallback;
        }
        String trimmed = raw.strip().replaceAll("\\s+", " ");
        if (trimmed.isEmpty()) {
            return fallback;
        }
        if (trimmed.length() <= maxLength) {
            return trimmed;
        }
        return trimmed.substring(0, maxLength);
    }

    private static ChatConversationSummary toSummary(ChatConversationRow row) {
        return new ChatConversationSummary(
                row.getConversationId(),
                row.getChannelCode(),
                row.getTitle(),
                row.getLastMessageAt(),
                row.getCreatedAt()
        );
    }
}