package com.example.agent.business;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import com.example.agent.business.order.adapter.persistence.mapper.OrderQueryMapper;
import com.example.agent.business.logistics.adapter.persistence.mapper.LogisticsQueryMapper;
import com.example.agent.business.tenant.config.TenantMybatisConfiguration;
import com.example.agent.business.tenant.context.TenantScope;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.mapping.ResultMapping;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** 解析真实 Mapper 资源，检查安全范围、参数绑定和投影；不替代 MySQL 执行验证。 */
class BusinessDataMapperConfigurationTest {

    @ParameterizedTest
    @CsvSource({"order,orderId", "logistics,trackingNo"})
    void shouldBindOwnerAndIdentifierAsPreparedParametersWithoutManualTenantParam(String kind, String identifier) throws Exception {
        var statement = statement(kind);
        String untrustedId = "' OR 1=1 --";
        var sql = statement.getBoundSql(Map.of(
                "ownerUserId", "owner-input-value", identifier, untrustedId));

        assertThat(sql.getParameterMappings()).extracting(ParameterMapping::getProperty)
                .containsExactly("ownerUserId", identifier);
        assertThat(sql.getSql()).doesNotContain(untrustedId, "owner-input-value");
        assertThat(statement.isUseCache()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"order,o,s", "logistics,s,o"})
    void shouldRequireOwnerPredicatesTenantScopedJoinsAndAutomaticTenantRewrite(
            String kind, String mainAlias, String joinAlias) throws Exception {
        var bound = statement(kind).getBoundSql(Map.of(
                "ownerUserId", "u", "orderId", "1", "trackingNo", "track"));
        String sql = bound.getSql().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        String where = sql.substring(sql.indexOf(" where "));

        assertThat(where).contains("o.owner_user_id = ?")
                .doesNotContain("tenant_id = ?", " or ");
        assertThat(sql).containsPattern("(?:s\\.tenant_id = o\\.tenant_id|o\\.tenant_id = s\\.tenant_id)");
        assertThat(sql).containsPattern("(?:s\\.order_id = o\\.order_id|o\\.order_id = s\\.order_id)");
        if (kind.equals("order")) {
            assertThat(sql).contains("left join");
            assertThat(where).contains("o.order_id = ?");
        } else {
            assertThat(sql).contains("inner join");
            assertThat(where).contains("s.tracking_no = ?");
        }

        TenantMybatisConfiguration tenantConfig = new TenantMybatisConfiguration();
        TenantLineInnerInterceptor interceptor = new TenantLineInnerInterceptor(tenantConfig.tenantLineHandler());
        String rewritten;
        try (TenantScope ignored = TenantScope.open("tenant-a")) {
            rewritten = interceptor.parserSingle(bound.getSql(), null)
                    .replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        }
        String rewrittenWhere = rewritten.substring(rewritten.indexOf(" where "));
        String rewrittenJoin = rewritten.substring(0, rewritten.indexOf(" where "));
        if (kind.equals("order")) {
            // LEFT JOIN 主表条件落在 WHERE，右表条件必须落在 ON 子句，避免把无运单订单过滤掉。
            assertThat(rewrittenWhere).contains(mainAlias + ".tenant_id = 'tenant-a'");
            assertThat(rewrittenJoin).contains(joinAlias + ".tenant_id = 'tenant-a'");
            assertThat(rewrittenWhere).doesNotContain(joinAlias + ".tenant_id");
        } else {
            // INNER JOIN 两张表都必须带上租户过滤条件。
            assertThat(rewritten)
                    .contains(mainAlias + ".tenant_id = 'tenant-a'")
                    .contains(joinAlias + ".tenant_id = 'tenant-a'");
        }
    }

    @ParameterizedTest
    @CsvSource({"order", "logistics"})
    void shouldProjectOnlyTheExpectedBusinessFields(String kind) throws Exception {
        var result = statement(kind).getResultMaps().get(0);
        assertThat(result.getType().getSimpleName())
                .isEqualTo(kind.equals("order") ? "OrderQueryRow" : "LogisticsQueryRow");
        Map<String, String> expected = kind.equals("order")
                ? Map.of("orderId", "order_id", "shippingStatus", "shipping_status",
                        "carrier", "carrier", "trackingNo", "tracking_no")
                : Map.of("trackingNo", "tracking_no", "currentLocation", "current_location",
                        "latestEvent", "latest_event");
        assertThat(result.getResultMappings().stream()
                .collect(Collectors.toMap(ResultMapping::getProperty, ResultMapping::getColumn)))
                .containsExactlyInAnyOrderEntriesOf(expected);
    }

    private static MappedStatement statement(String kind) throws Exception {
        var yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        var properties = yaml.getObject();
        assertThat(properties).isNotNull();
        String location = properties.getProperty("mybatis-plus.mapper-locations");
        assertThat(location).isNotBlank();
        String filename = kind.equals("order") ? "OrderQueryMapper.xml" : "LogisticsQueryMapper.xml";
        var resource = Arrays.stream(new PathMatchingResourcePatternResolver().getResources(location))
                .filter(candidate -> filename.equals(candidate.getFilename())).findFirst().orElseThrow();
        var configuration = new MybatisConfiguration();
        try (var stream = resource.getInputStream()) {
            new XMLMapperBuilder(stream, configuration, resource.getDescription(),
                    configuration.getSqlFragments()).parse();
        }
        Class<?> mapper = kind.equals("order") ? OrderQueryMapper.class : LogisticsQueryMapper.class;
        String method = kind.equals("order") ? "findOwnedOrder" : "findOwnedLogistics";
        return configuration.getMappedStatement(mapper.getName() + "." + method);
    }
}
