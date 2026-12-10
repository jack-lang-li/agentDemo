package com.example.agent.business.chat.adapter.persistence.mapper;

import com.example.agent.business.chat.adapter.persistence.model.ChatMessageRow;
import com.example.agent.business.chat.adapter.persistence.model.ChatToolTraceRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/** 聊天消息与工具轨迹表持久化入口（租户过滤与写入补齐由全局拦截器自动完成）。 */
@Mapper
public interface ChatMessageMapper {

    int findMaxSeqNo(@Param("conversationId") String conversationId);

    int insertMessage(ChatMessageRow row);

    List<ChatMessageRow> findRecentCompletedMessages(
            @Param("ownerUserId") String ownerUserId,
            @Param("conversationId") String conversationId,
            @Param("limit") int limit);

    List<ChatMessageRow> findOwnedMessages(
            @Param("ownerUserId") String ownerUserId,
            @Param("conversationId") String conversationId);

    int insertToolTrace(ChatToolTraceRow row);

    List<ChatToolTraceRow> findOwnedToolTraces(
            @Param("ownerUserId") String ownerUserId,
            @Param("conversationId") String conversationId);
}