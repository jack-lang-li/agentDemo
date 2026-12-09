package com.example.agent.business.tenant.config;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.exceptions.MybatisPlusException;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import com.example.agent.business.tenant.context.TenantScope;
import org.apache.ibatis.builder.StaticSqlSource;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlCommandType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 租户写入守卫单元测试：覆盖 INSERT、UPDATE、DELETE、不支持语句及与租户改写插件的串联行为。
 */
class TenantWriteGuardInnerInterceptorTest {

    private final TenantLineHandler tenantLineHandler =
            new TenantMybatisConfiguration().tenantLineHandler();

    private final TenantWriteGuardInnerInterceptor guard =
            new TenantWriteGuardInnerInterceptor(tenantLineHandler);

    private final TenantLineInnerInterceptor tenantInterceptor =
            new TenantLineInnerInterceptor(tenantLineHandler);

    @Test
    void shouldAllowStandardSingleAndBatchInsertWithoutTenantColumn() {
        String singleInsert =
                "INSERT INTO biz_order (order_id, owner_user_id) VALUES (?, ?)";
        String batchInsert =
                "INSERT INTO biz_order (order_id, owner_user_id) VALUES (?, ?), (?, ?)";

        assertThatCode(() -> guard.parserMulti(singleInsert, null))
                .doesNotThrowAnyException();
        assertThatCode(() -> guard.parserMulti(batchInsert, null))
                .doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "INSERT INTO biz_order (tenant_id, order_id) VALUES (?, ?)",
            "INSERT INTO biz_order (order_id, TENANT_ID) VALUES (?, ?)",
            "INSERT INTO `biz_order` (`Tenant_Id`, `order_id`) VALUES (?, ?)",
            "INSERT INTO biz_order (\"tenant_id\", order_id) VALUES (?, ?)"
    })
    void shouldRejectInsertWithExplicitTenantColumn(String sql) {
        assertThatThrownBy(() -> guard.parserMulti(sql, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("禁止显式指定 tenant_id");
    }

    @Test
    void shouldRejectInsertWithoutColumnList() {
        String sql = "INSERT INTO biz_order VALUES (?, ?)";

        assertThatThrownBy(() -> guard.parserMulti(sql, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("必须显式列出列名");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "INSERT INTO biz_order (order_id) VALUES (?) ON DUPLICATE KEY UPDATE order_id = ?",
            "INSERT INTO biz_order (order_id) SELECT order_id FROM biz_order",
            "INSERT INTO biz_order SET order_id = ?"
    })
    void shouldRejectUnsupportedInsertForms(String sql) {
        assertThatThrownBy(() -> guard.parserMulti(sql, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("暂不支持");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE biz_order SET shipping_status = ? WHERE order_id = ?",
            "UPDATE biz_order o SET o.shipping_status = ? WHERE o.order_id = ?",
            "UPDATE biz_order SET shipping_status = ? WHERE order_id IN (SELECT order_id FROM biz_order_shipment)"
    })
    void shouldAllowStandardSingleTableUpdateWithoutTenantColumnChange(String sql) {
        assertThatCode(() -> guard.parserMulti(sql, null))
                .doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE biz_order SET tenant_id = ? WHERE order_id = ?",
            "UPDATE biz_order SET shipping_status = ?, TENANT_ID = ? WHERE order_id = ?",
            "UPDATE biz_order o SET o.`Tenant_Id` = ?, o.shipping_status = ? WHERE o.order_id = ?",
            "UPDATE biz_order SET \"tenant_id\" = ? WHERE order_id = ?"
    })
    void shouldRejectUpdateModifyingTenantColumn(String sql) {
        assertThatThrownBy(() -> guard.parserMulti(sql, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("禁止修改 tenant_id");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE biz_order o JOIN biz_order_shipment s ON s.order_id = o.order_id SET o.shipping_status = ?",
            "UPDATE biz_order SET shipping_status = ? FROM biz_order_shipment WHERE biz_order.order_id = biz_order_shipment.order_id"
    })
    void shouldRejectMultiTableUpdate(String sql) {
        assertThatThrownBy(() -> guard.parserMulti(sql, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("多表 UPDATE");
    }

    @Test
    void shouldAllowStandardSingleTableDelete() {
        String sql = "DELETE FROM biz_order WHERE order_id = ?";

        assertThatCode(() -> guard.parserMulti(sql, null))
                .doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "DELETE o FROM biz_order o JOIN biz_order_shipment s ON s.order_id = o.order_id WHERE o.order_id = ?",
            "DELETE FROM biz_order USING biz_order_shipment WHERE biz_order.order_id = biz_order_shipment.order_id"
    })
    void shouldRejectMultiTableDelete(String sql) {
        assertThatThrownBy(() -> guard.parserMulti(sql, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("多表 DELETE");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "INSERT INTO iam_permission (permission_code) VALUES (?)",
            "INSERT INTO `iam_permission` (permission_code) VALUES (?)",
            "INSERT INTO agent_db.iam_permission (permission_code) VALUES (?)",
            "UPDATE iam_permission SET permission_code = ? WHERE permission_code = ?",
            "DELETE FROM iam_permission WHERE permission_code = ?"
    })
    void shouldAllowSharedTableWritesWithoutRestriction(String sql) {
        assertThatCode(() -> guard.parserMulti(sql, null))
                .doesNotThrowAnyException();
    }

    @Test
    void shouldRejectUnsupportedWriteStatementTypesLikeReplaceInto() {
        String replaceSql = "REPLACE INTO biz_order (order_id, owner_user_id) VALUES (?, ?)";

        assertThatThrownBy(() -> guard.parserMulti(replaceSql, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("暂不支持");
    }

    @Test
    void shouldRejectInvalidSqlInsteadOfFallingBack() {
        assertThatThrownBy(() -> guard.parserMulti("INSERT INTO ???", null))
                .isInstanceOf(MybatisPlusException.class);
    }

    @Test
    void shouldFillTenantAfterGuardPassesAndRejectWriteWithoutTenantScope() {
        String insertSql = "INSERT INTO biz_order (order_id, owner_user_id) VALUES (?, ?)";
        String updateSql = "UPDATE biz_order SET shipping_status = ? WHERE order_id = ?";
        String deleteSql = "DELETE FROM biz_order WHERE order_id = ?";

        // 缺少租户作用域时，租户插件会明确拒绝写入。
        guard.parserMulti(insertSql, null);
        assertThatThrownBy(() -> tenantInterceptor.parserMulti(insertSql, null))
                .isInstanceOf(IllegalStateException.class);

        try (TenantScope ignored = TenantScope.open("tenant-a")) {
            guard.parserMulti(insertSql, null);
            String rewrittenInsert = normalizeSql(tenantInterceptor.parserMulti(insertSql, null));
            assertThat(rewrittenInsert)
                    .contains("tenant_id")
                    .contains("'tenant-a'");

            guard.parserMulti(updateSql, null);
            String rewrittenUpdate = normalizeSql(tenantInterceptor.parserMulti(updateSql, null));
            assertThat(rewrittenUpdate)
                    .contains("where order_id = ? and tenant_id = 'tenant-a'");

            guard.parserMulti(deleteSql, null);
            String rewrittenDelete = normalizeSql(tenantInterceptor.parserMulti(deleteSql, null));
            assertThat(rewrittenDelete)
                    .contains("where order_id = ? and tenant_id = 'tenant-a'");
        }
    }

    @Test
    void shouldValidateRawSqlThroughBeforeUpdateHook() {
        MappedStatement validInsert = mappedStatement(
                "validInsert",
                SqlCommandType.INSERT,
                "INSERT INTO biz_order (order_id, owner_user_id) VALUES (?, ?)"
        );
        MappedStatement invalidInsert = mappedStatement(
                "invalidInsert",
                SqlCommandType.INSERT,
                "INSERT INTO biz_order (tenant_id, order_id) VALUES (?, ?)"
        );
        MappedStatement invalidUpdate = mappedStatement(
                "invalidUpdate",
                SqlCommandType.UPDATE,
                "UPDATE biz_order SET tenant_id = ? WHERE order_id = ?"
        );

        assertThatCode(() -> guard.beforeUpdate(null, validInsert, null))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> guard.beforeUpdate(null, invalidInsert, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("禁止显式指定 tenant_id");
        assertThatThrownBy(() -> guard.beforeUpdate(null, invalidUpdate, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("禁止修改 tenant_id");
    }

    private static MappedStatement mappedStatement(
            String id, SqlCommandType commandType, String sql) {

        MybatisConfiguration configuration = new MybatisConfiguration();
        StaticSqlSource sqlSource = new StaticSqlSource(configuration, sql);
        return new MappedStatement.Builder(configuration, id, sqlSource, commandType).build();
    }

    private static String normalizeSql(String sql) {
        return sql.replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}
