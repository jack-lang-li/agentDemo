package com.example.agent.business.chat.web;

import com.example.agent.business.chat.application.ChatConversationService;
import com.example.agent.business.chat.application.model.ChatConversationDetail;
import com.example.agent.business.chat.application.model.ChatConversationSummary;
import com.example.agent.business.chat.dto.CreateConversationRequest;
import com.example.agent.business.chat.execution.ChatExecutorCodes;
import com.example.agent.business.identity.api.CurrentCallerProvider;
import com.example.agent.business.security.authorization.CallerAuthorization;
import com.example.agent.business.security.permission.BusinessPermissions;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 本人聊天会话管理与历史消息查询接口。
 */
@RestController
@RequestMapping("/api/chat/conversations")
@RequiredArgsConstructor
public class ChatConversationController {

    private final ChatConversationService chatConversationService;
    private final CurrentCallerProvider currentCallerProvider;

    @PostMapping
    public ResponseEntity<ChatConversationSummary> createConversation(
            @Valid @RequestBody CreateConversationRequest request) {

        CallerAuthorization authorization =
                currentCallerProvider.requireCurrentAuthorization();
        requireChannelPermission(authorization, request.getChannelCode());

        ChatConversationSummary summary = chatConversationService.createConversation(
                authorization.caller(),
                request.getChannelCode(),
                request.getTitle()
        );
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(summary);
    }

    @GetMapping
    public ResponseEntity<List<ChatConversationSummary>> listConversations(
            @RequestParam(name = "limit", defaultValue = "20") int limit) {

        CallerAuthorization authorization =
                currentCallerProvider.requireCurrentAuthorization();
        List<ChatConversationSummary> list = chatConversationService.listOwnedConversations(
                authorization.caller(),
                limit
        );
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(list);
    }

    @GetMapping("/{conversationId}/messages")
    public ResponseEntity<ChatConversationDetail> getConversationMessages(
            @PathVariable("conversationId") String conversationId) {

        CallerAuthorization authorization =
                currentCallerProvider.requireCurrentAuthorization();
        ChatConversationDetail detail = chatConversationService.getOwnedConversationDetail(
                authorization.caller(),
                conversationId
        );
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(detail);
    }

    /** 复核调用者持有目标聊天通道对应的入口权限。 */
    private void requireChannelPermission(
            CallerAuthorization authorization, String channelCode) {

        if (ChatExecutorCodes.LOCAL_AGENT.equals(channelCode)) {
            authorization.requirePermission(BusinessPermissions.CHAT_AGENT_INVOKE);
            return;
        }
        if (ChatExecutorCodes.DIFY_WORKFLOW.equals(channelCode)) {
            authorization.requirePermission(BusinessPermissions.CHAT_WORKFLOW_INVOKE);
            return;
        }
        throw new IllegalArgumentException("不支持的聊天通道编码：" + channelCode);
    }
}