package com.example.agent.business.tenant;

import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.example.agent.business.tenant.config.TenantMybatisConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 新表租户规范自检：扫描全部 Flyway MySQL 迁移脚本。
 * 除共享表豁免外，每张业务表都必须包含非空 tenant_id、租户前缀键以及带租户的跨表外键。
 */
class TenantTableConventionTest {

    private static final Pattern CREATE_TABLE_PATTERN = Pattern.compile(
            "create\\s+table\\s+`?([a-z0-9_]+)`?\\s*\\((.*?)\\)\\s*engine\\s*=",
            Pattern.DOTALL
    );
    private static final Pattern TENANT_COLUMN_PATTERN = Pattern.compile(
            "\\btenant_id\\s+varchar\\(\\d+\\)\\s+not\\s+null\\b"
    );
    private static final Pattern TENANT_PREFIX_KEY_PATTERN = Pattern.compile(
            "(?:primary\\s+key|unique\\s+key\\s+[a-z0-9_]+)\\s*\\(\\s*tenant_id\\b"
    );
    private static final Pattern FOREIGN_KEY_PATTERN = Pattern.compile(
            "foreign\\s+key\\s*\\(([^)]+)\\)\\s*references\\s+`?([a-z0-9_]+)`?\\s*\\(([^)]+)\\)"
    );

    private final TenantLineHandler tenantLineHandler =
            new TenantMybatisConfiguration().tenantLineHandler();

    @Test
    void shouldEnforceTenantColumnKeyAndForeignKeyConventionsAcrossAllMigrations() throws IOException {
        Resource[] resources = new PathMatchingResourcePatternResolver()
                .getResources("classpath*:db/migration/mysql/V*.sql");
        assertThat(resources).isNotEmpty();

        List<String> checkedTenantTables = new ArrayList<>();
        List<String> checkedSharedTables = new ArrayList<>();

        for (Resource resource : resources) {
            String normalizedSql = stripLineComments(resource.getContentAsString(StandardCharsets.UTF_8))
                    .toLowerCase(Locale.ROOT);
            checkTablesInMigration(normalizedSql, resource.getFilename(), checkedTenantTables, checkedSharedTables);
        }

        // 确保脚本确实被正确扫描，避免正则失配导致假绿。
        assertThat(checkedTenantTables)
                .contains("iam_user", "iam_local_account", "iam_role", "iam_user_role",
                        "iam_role_permission", "biz_order", "biz_order_shipment",
                        "biz_chat_conversation", "biz_chat_message", "biz_chat_tool_trace");
        assertThat(checkedSharedTables).containsExactly("iam_permission");
    }

    /** 逐个检查迁移文件中的 CREATE TABLE 定义。 */
    private void checkTablesInMigration(
            String normalizedSql,
            String filename,
            List<String> checkedTenantTables,
            List<String> checkedSharedTables) {

        Matcher matcher = CREATE_TABLE_PATTERN.matcher(normalizedSql);
        while (matcher.find()) {
            String tableName = matcher.group(1);
            String tableBody = matcher.group(2);

            if (tenantLineHandler.ignoreTable(tableName)) {
                checkedSharedTables.add(tableName);
                continue;
            }

            checkedTenantTables.add(tableName);
            verifyTenantTableDefinition(filename, tableName, tableBody);
        }
    }

    /** 校验非共享表具备非空租户列、租户前缀主键/唯一键，以及指向租户表的复合外键。 */
    private void verifyTenantTableDefinition(String filename, String tableName, String tableBody) {
        assertThat(TENANT_COLUMN_PATTERN.matcher(tableBody).find())
                .as("%s 中的表 %s 必须定义 tenant_id VARCHAR(...) NOT NULL", filename, tableName)
                .isTrue();

        assertThat(TENANT_PREFIX_KEY_PATTERN.matcher(tableBody).find())
                .as("%s 中的表 %s 必须有以 tenant_id 开头的主键或唯一键", filename, tableName)
                .isTrue();

        verifyTenantScopedForeignKeys(filename, tableName, tableBody);
    }

    /** 只要外键指向非共享表，外键双方都必须包含 tenant_id，防止跨租户关联。 */
    private void verifyTenantScopedForeignKeys(String filename, String tableName, String tableBody) {
        Matcher fkMatcher = FOREIGN_KEY_PATTERN.matcher(tableBody);
        while (fkMatcher.find()) {
            String localColumns = fkMatcher.group(1);
            String referencedTable = fkMatcher.group(2);
            String referencedColumns = fkMatcher.group(3);

            if (tenantLineHandler.ignoreTable(referencedTable)) {
                continue;
            }

            assertThat(localColumns)
                    .as("%s 中的表 %s 引用租户表 %s 时，外键列必须包含 tenant_id",
                            filename, tableName, referencedTable)
                    .contains("tenant_id");
            assertThat(referencedColumns)
                    .as("%s 中的表 %s 引用租户表 %s 时，被引用列必须包含 tenant_id",
                            filename, tableName, referencedTable)
                    .contains("tenant_id");
        }
    }

    /** 逐行移除 SQL 的 -- 注释，避免注释文本干扰结构匹配。 */
    private static String stripLineComments(String content) {
        String[] lines = content.split("\\R");
        StringBuilder cleaned = new StringBuilder();
        for (String line : lines) {
            int commentIndex = line.indexOf("--");
            if (commentIndex >= 0) {
                cleaned.append(line, 0, commentIndex);
            } else {
                cleaned.append(line);
            }
            cleaned.append('\n');
        }
        return cleaned.toString();
    }
}
