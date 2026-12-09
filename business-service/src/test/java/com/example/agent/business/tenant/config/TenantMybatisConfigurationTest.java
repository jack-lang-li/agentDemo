package com.example.agent.business.tenant.config;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.exceptions.MybatisPlusException;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import com.example.agent.business.identity.adapter.persistence.mapper.LocalAccountMapper;
import com.example.agent.business.logistics.adapter.persistence.mapper.LogisticsQueryMapper;
import com.example.agent.business.order.adapter.persistence.mapper.OrderQueryMapper;
import com.example.agent.business.tenant.context.TenantScope;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.MappedStatement;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证 MyBatis-Plus 租户拦截器对真实 XML、注解 SQL、QueryWrapper、子查询、UNION、
 * 共享表豁免、新表默认过滤以及缺失作用域与非法 SQL 的实际改写行为。
 */
class TenantMybatisConfigurationTest {

    private final TenantMybatisConfiguration config = new TenantMybatisConfiguration();
    private final TenantLineHandler handler = config.tenantLineHandler();
    private final TenantLineInnerInterceptor interceptor = new TenantLineInnerInterceptor(handler);

    @Test
    void shouldRegisterWriteGuardBeforeTenantLineInnerInterceptor() {
        MybatisPlusInterceptor mybatisPlusInterceptor = config.mybatisPlusInterceptor(handler);
        assertThat(mybatisPlusInterceptor.getInterceptors()).hasSize(2);
        assertThat(mybatisPlusInterceptor.getInterceptors().get(0))
                .isInstanceOf(TenantWriteGuardInnerInterceptor.class);
        assertThat(mybatisPlusInterceptor.getInterceptors().get(1))
                .isInstanceOf(TenantLineInnerInterceptor.class);
    }

    @Test
    void shouldExemptOnlySharedPermissionTableWithNormalizedNames() {
        assertThat(handler.ignoreTable("iam_permission")).isTrue();
        assertThat(handler.ignoreTable("IAM_PERMISSION")).isTrue();
        assertThat(handler.ignoreTable("`iam_permission`")).isTrue();
        assertThat(handler.ignoreTable("\"iam_permission\"")).isTrue();
        assertThat(handler.ignoreTable("agent_db.iam_permission")).isTrue();
        assertThat(handler.ignoreTable("`agent_db`.`iam_permission`")).isTrue();

        assertThat(handler.ignoreTable("biz_order")).isFalse();
        assertThat(handler.ignoreTable("biz_order_shipment")).isFalse();
        assertThat(handler.ignoreTable("iam_user")).isFalse();
        assertThat(handler.ignoreTable("biz_new_future_table")).isFalse();
    }

    @Test
    void shouldRewriteRealOrderLogisticsAndIdentityMapperXmlStatements() throws Exception {
        String orderSql = boundXmlSql("mapper/order/OrderQueryMapper.xml",
                OrderQueryMapper.class, "findOwnedOrder",
                Map.of("ownerUserId", "u1", "orderId", "10001"));
        String logisticsSql = boundXmlSql("mapper/logistics/LogisticsQueryMapper.xml",
                LogisticsQueryMapper.class, "findOwnedLogistics",
                Map.of("ownerUserId", "u1", "trackingNo", "SF1"));
        String loginSql = boundXmlSql("mapper/identity/LocalAccountMapper.xml",
                LocalAccountMapper.class, "findLoginAccount",
                Map.of("tenantId", "tenant-a", "username", "alice"));
        String permSql = boundXmlSql("mapper/identity/LocalAccountMapper.xml",
                LocalAccountMapper.class, "findPermissionCodes",
                Map.of("tenantId", "tenant-a", "userId", "u1"));

        try (TenantScope ignored = TenantScope.open("tenant-a")) {
            String rewrittenOrder = normalizeSql(interceptor.parserSingle(orderSql, null));
            String orderJoin = rewrittenOrder.substring(0, rewrittenOrder.indexOf(" where "));
            String orderWhere = rewrittenOrder.substring(rewrittenOrder.indexOf(" where "));
            assertThat(orderWhere).contains("o.tenant_id = 'tenant-a'");
            assertThat(orderJoin).contains("s.tenant_id = 'tenant-a'");
            assertThat(orderWhere).doesNotContain("s.tenant_id");

            String rewrittenLogistics = normalizeSql(interceptor.parserSingle(logisticsSql, null));
            assertThat(rewrittenLogistics)
                    .contains("s.tenant_id = 'tenant-a'")
                    .contains("o.tenant_id = 'tenant-a'");

            String rewrittenLogin = normalizeSql(interceptor.parserSingle(loginSql, null));
            assertThat(rewrittenLogin)
                    .contains("a.tenant_id = 'tenant-a'")
                    .contains("u.tenant_id = 'tenant-a'");

            String rewrittenPerm = normalizeSql(interceptor.parserSingle(permSql, null));
            assertThat(rewrittenPerm)
                    .contains("ur.tenant_id = 'tenant-a'")
                    .contains("r.tenant_id = 'tenant-a'")
                    .contains("rp.tenant_id = 'tenant-a'")
                    .doesNotContainPattern("(?<![a-z0-9_])p\\.tenant_id");
        }
    }

    @Test
    void shouldRewriteAnnotatedSqlMybatisPlusQueryWrapperSubqueryUnionAndFutureTable() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.addMapper(SampleAnnotatedMapper.class);
        MappedStatement annotatedStatement = configuration.getMappedStatement(
                SampleAnnotatedMapper.class.getName() + ".findByCode");
        String annotatedSql = annotatedStatement.getBoundSql(Map.of("code", "C1")).getSql();

        // 使用真实 MyBatis-Plus TableInfo 与 QueryWrapper 构造查询 SQL，验证常规查询改写。
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(configuration, "");
        TableInfoHelper.initTableInfo(assistant, SampleEntity.class);
        QueryWrapper<SampleEntity> wrapper = new QueryWrapper<SampleEntity>()
                .select("order_id")
                .eq("owner_user_id", "u1");
        String mpSql = "SELECT " + wrapper.getSqlSelect()
                + " FROM biz_order WHERE " + wrapper.getTargetSql();

        String subquerySql = "SELECT o.order_id FROM biz_order o "
                + "WHERE o.order_id IN (SELECT s.order_id FROM biz_order_shipment s WHERE s.carrier = 'SF')";
        String unionSql = "SELECT o.order_id FROM biz_order o WHERE o.owner_user_id = 'u1' "
                + "UNION SELECT s.order_id FROM biz_order_shipment s WHERE s.carrier = 'SF'";
        String futureTableSql = "SELECT f.id FROM biz_new_future_table f WHERE f.code = 'X'";

        try (TenantScope ignored = TenantScope.open("tenant-a")) {
            assertThat(normalizeSql(interceptor.parserSingle(annotatedSql, null)))
                    .contains("f.tenant_id = 'tenant-a'");
            assertThat(normalizeSql(interceptor.parserSingle(mpSql, null)))
                    .contains("tenant_id = 'tenant-a'");
            assertThat(normalizeSql(interceptor.parserSingle(subquerySql, null)))
                    .contains("o.tenant_id = 'tenant-a'")
                    .contains("s.tenant_id = 'tenant-a'");
            assertThat(normalizeSql(interceptor.parserSingle(unionSql, null)))
                    .contains("o.tenant_id = 'tenant-a'")
                    .contains("s.tenant_id = 'tenant-a'");
            assertThat(normalizeSql(interceptor.parserSingle(futureTableSql, null)))
                    .contains("f.tenant_id = 'tenant-a'");
        }
    }

    @Test
    void shouldRejectTenantTableRewriteWhenTenantScopeIsMissing() {
        assertThatThrownBy(() -> interceptor.parserSingle(
                "SELECT o.order_id FROM biz_order o WHERE o.order_id = '10001'", null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void shouldFailInsteadOfFallingBackToOriginalSqlWhenParsingFails() {
        try (TenantScope ignored = TenantScope.open("tenant-a")) {
            assertThatThrownBy(() -> interceptor.parserSingle("SELECT FROM WHERE", null))
                    .isInstanceOf(MybatisPlusException.class);
        }
    }

    private static String boundXmlSql(
            String resourcePath, Class<?> mapperClass, String method, Map<String, Object> params) throws Exception {
        MybatisConfiguration configuration = new MybatisConfiguration();
        ClassPathResource resource = new ClassPathResource(resourcePath);
        try (var stream = resource.getInputStream()) {
            new XMLMapperBuilder(stream, configuration, resource.getDescription(),
                    configuration.getSqlFragments()).parse();
        }
        return configuration.getMappedStatement(mapperClass.getName() + "." + method)
                .getBoundSql(params).getSql();
    }

    private static String normalizeSql(String sql) {
        return sql.replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    interface SampleAnnotatedMapper {
        @Select("SELECT f.id FROM biz_new_future_table f WHERE f.code = #{code}")
        String findByCode(String code);
    }

    @TableName("biz_order")
    static class SampleEntity {
        private String orderId;
        private String ownerUserId;
    }

    interface SampleBaseMapper extends BaseMapper<SampleEntity> {
    }
}
