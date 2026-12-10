package com.example.agent.business.chat.adapter.persistence.mapper;

import com.example.agent.business.chat.adapter.persistence.model.ChatConversationRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;
/** 聊天会话表持久化入口（租户过滤与写入补齐由全局拦截器自动完成）。 */
@Mapper
public interface ChatConversationMapper {

    int insertConversation(ChatConversationRow row);

    ChatConversationRow findOwnedConversation(
            @Param("ownerUserId") String ownerUserId,
            @Param("conversationId") String conversationId);

    List<ChatConversationRow> listOwnedConversations(
            @Param("ownerUserId") String ownerUserId,
            @Param("limit") int limit);

    int updateLastMessageAt(
            @Param("ownerUserId") String ownerUserId,
            @Param("conversationId") String conversationId,
            @Param("lastMessageAt") LocalDateTime lastMessageAt);
}
