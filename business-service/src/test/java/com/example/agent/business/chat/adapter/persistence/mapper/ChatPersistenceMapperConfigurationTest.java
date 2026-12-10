package com.example.agent.business.chat.adapter.persistence.mapper;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import com.example.agent.business.chat.adapter.persistence.model.ChatConversationRow;
import com.example.agent.business.chat.adapter.persistence.model.ChatMessageRow;
import com.example.agent.business.chat.adapter.persistence.model.ChatToolTraceRow;
import com.example.agent.business.tenant.config.TenantMybatisConfiguration;
import com.example.agent.business.tenant.config.TenantWriteGuardInnerInterceptor;
import com.example.agent.business.tenant.context.TenantScope;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.MappedStatement;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * 解析真实聊天持久化 Mapper XML，验证所有写 SQL 通过 T2 写入守卫并由 T1 自动补租户，
 * 所有读 SQL 均禁用二级缓存并自动附加租户与本人归属条件。
 */
class ChatPersistenceMapperConfigurationTest {

    private final TenantLineHandler tenantLineHandler =
            new TenantMybatisConfiguration().tenantLineHandler();
    private final TenantWriteGuardInnerInterceptor writeGuard =
            new TenantWriteGuardInnerInterceptor(tenantLineHandler);
    private final TenantLineInnerInterceptor tenantInterceptor =
            new TenantLineInnerInterceptor(tenantLineHandler);

    @Test
    void shouldPassWriteGuardAndAutoInjectTenantForAllChatWriteStatements() throws Exception {
        MybatisConfiguration configuration = loadChatMappers();

        ChatConversationRow conversation = new ChatConversationRow();
        conversation.setConversationId("conv-1");
        conversation.setOwnerUserId("u-1");
        conversation.setChannelCode("local-agent");
        conversation.setTitle("测试会话");
        conversation.setLastMessageAt(LocalDateTime.now());

        ChatMessageRow message = new ChatMessageRow();
        message.setMessageId("msg-1");
        message.setConversationId("conv-1");
        message.setSeqNo(1);
        message.setRole("USER");
        message.setContent("你好");
        message.setStatus("COMPLETED");

        ChatToolTraceRow trace = new ChatToolTraceRow();
        trace.setTraceId("trace-1");
        trace.setConversationId("conv-1");
        trace.setAssistantMessageId("msg-2");
        trace.setCallId("call-1");
        trace.setToolName("query_order");
        trace.setArgumentsJson("{\"orderId\":\"10001\"}");
        trace.setResultJson("{\"status\":\"SUCCESS\"}");
        trace.setStatus("SUCCESS");
        trace.setDurationMs(12L);

        verifyWriteSql(configuration, ChatConversationMapper.class, "insertConversation", conversation);
        verifyWriteSql(configuration, ChatConversationMapper.class, "updateLastMessageAt",
                Map.of("ownerUserId", "u-1", "conversationId", "conv-1", "lastMessageAt", LocalDateTime.now()));
        verifyWriteSql(configuration, ChatMessageMapper.class, "insertMessage", message);
        verifyWriteSql(configuration, ChatMessageMapper.class, "insertToolTrace", trace);
    }

    @Test
    void shouldEnforceNoCacheOwnerFilterAndTenantRewriteForAllChatQueries() throws Exception {
        MybatisConfiguration configuration = loadChatMappers();

        String findConv = verifyReadSql(configuration, ChatConversationMapper.class, "findOwnedConversation",
                Map.of("ownerUserId", "u-1", "conversationId", "conv-1"));
        assertThat(findConv).contains("c.owner_user_id = ?").contains("c.tenant_id = 'tenant-a'");

        String listConv = verifyReadSql(configuration, ChatConversationMapper.class, "listOwnedConversations",
                Map.of("ownerUserId", "u-1", "limit", 20));
        assertThat(listConv).contains("c.owner_user_id = ?").contains("c.tenant_id = 'tenant-a'");

        String maxSeq = verifyReadSql(configuration, ChatMessageMapper.class, "findMaxSeqNo",
                Map.of("conversationId", "conv-1"));
        assertThat(maxSeq).contains("m.tenant_id = 'tenant-a'");

        String recentMsgs = verifyReadSql(configuration, ChatMessageMapper.class, "findRecentCompletedMessages",
                Map.of("ownerUserId", "u-1", "conversationId", "conv-1", "limit", 20));
        assertThat(recentMsgs)
                .contains("c.owner_user_id = ?")
                .contains("m.status = 'completed'")
                .contains("m.tenant_id = 'tenant-a'")
                .contains("c.tenant_id = 'tenant-a'");

        String ownedMsgs = verifyReadSql(configuration, ChatMessageMapper.class, "findOwnedMessages",
                Map.of("ownerUserId", "u-1", "conversationId", "conv-1"));
        assertThat(ownedMsgs)
                .contains("c.owner_user_id = ?")
                .contains("m.tenant_id = 'tenant-a'")
                .contains("c.tenant_id = 'tenant-a'");

        String ownedTraces = verifyReadSql(configuration, ChatMessageMapper.class, "findOwnedToolTraces",
                Map.of("ownerUserId", "u-1", "conversationId", "conv-1"));
        assertThat(ownedTraces)
                .contains("c.owner_user_id = ?")
                .contains("t.tenant_id = 'tenant-a'")
                .contains("c.tenant_id = 'tenant-a'");
    }

    private void verifyWriteSql(
            MybatisConfiguration configuration, Class<?> mapperClass, String method, Object param) {

        MappedStatement statement = configuration.getMappedStatement(mapperClass.getName() + "." + method);
        String rawSql = statement.getBoundSql(param).getSql();

        assertThatCode(() -> writeGuard.parserMulti(rawSql, null)).doesNotThrowAnyException();

        try (TenantScope ignored = TenantScope.open("tenant-a")) {
            String rewritten = normalizeSql(tenantInterceptor.parserMulti(rawSql, null));
            assertThat(rewritten).contains("tenant_id").contains("'tenant-a'");
        }
    }

    private String verifyReadSql(
            MybatisConfiguration configuration, Class<?> mapperClass, String method, Object param) {

        MappedStatement statement = configuration.getMappedStatement(mapperClass.getName() + "." + method);
        assertThat(statement.isUseCache()).isFalse();
        String rawSql = statement.getBoundSql(param).getSql();

        try (TenantScope ignored = TenantScope.open("tenant-a")) {
            return normalizeSql(tenantInterceptor.parserSingle(rawSql, null));
        }
    }

    private static MybatisConfiguration loadChatMappers() throws Exception {
        MybatisConfiguration configuration = new MybatisConfiguration();
        parseMapper(configuration, "mapper/chat/ChatConversationMapper.xml");
        parseMapper(configuration, "mapper/chat/ChatMessageMapper.xml");
        return configuration;
    }

    private static void parseMapper(MybatisConfiguration configuration, String path) throws Exception {
        ClassPathResource resource = new ClassPathResource(path);
        try (var stream = resource.getInputStream()) {
            new XMLMapperBuilder(stream, configuration, resource.getDescription(),
                    configuration.getSqlFragments()).parse();
        }
    }

    private static String normalizeSql(String sql) {
        return sql.replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}
