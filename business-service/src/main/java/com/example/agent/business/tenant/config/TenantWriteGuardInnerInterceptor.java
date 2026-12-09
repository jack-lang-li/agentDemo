package com.example.agent.business.tenant.config;


import com.baomidou.mybatisplus.core.toolkit.PluginUtils;
import com.baomidou.mybatisplus.extension.parser.JsqlParserSupport;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.InnerInterceptor;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.Values;
import net.sf.jsqlparser.statement.update.Update;
import net.sf.jsqlparser.statement.update.UpdateSet;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;

import java.util.List;
import java.util.Objects;

/**
 * 租户写入守卫：在 SQL 执行前检查增删改，只检查不改写。
 *
 * 租户值仍由 TenantLineInnerInterceptor 补齐，
 * 本类负责拒绝“业务显式写租户列”和“暂不支持的写入形式”。
 * 必须排在租户插件之前，才能看到业务原始 SQL。
 */
public final class TenantWriteGuardInnerInterceptor
        extends JsqlParserSupport implements InnerInterceptor {

    private static final String TENANT_COLUMN = "tenant_id";

    private final TenantLineHandler tenantLineHandler;

    public TenantWriteGuardInnerInterceptor(
            TenantLineHandler tenantLineHandler) {

        this.tenantLineHandler = Objects.requireNonNull(
                tenantLineHandler, "tenantLineHandler 不能为空"
        );
    }

    /** MyBatis 增删改的统一入口：解析 SQL 并逐条检查。 */
    @Override
    public void beforeUpdate(
            Executor executor,
            MappedStatement ms,
            Object parameter) {

        PluginUtils.MPBoundSql boundSql =
                PluginUtils.mpBoundSql(ms.getBoundSql(parameter));

        // 只为触发检查，返回值不使用，SQL 保持原样。
        parserMulti(boundSql.sql(), null);
    }

    @Override
    protected void processInsert(
            Insert insert, int index, String sql, Object obj) {

        String tableName = insert.getTable().getName();

        // 共享表没有租户列，不参与检查。
        if (tenantLineHandler.ignoreTable(tableName)) {
            return;
        }

        rejectUnsupportedInsertForm(insert, tableName);
        rejectMissingOrExplicitTenantColumn(insert, tableName);
    }

    /**
     * 只放行已审查的增删改语句类型，
     * 防止 REPLACE INTO 等未覆盖写语句被父类静默跳过。
     */
    @Override
    protected String processParser(
            Statement statement, int index, String sql, Object obj) {

        boolean supported = statement instanceof Insert
                || statement instanceof Update
                || statement instanceof Delete;

        if (!supported) {
            throw new IllegalStateException(
                    "暂不支持该写入语句类型: " + statement.getClass().getSimpleName()
            );
        }

        return super.processParser(statement, index, sql, obj);
    }

    @Override
    protected void processUpdate(
            Update update, int index, String sql, Object obj) {

        if (update.getTable() == null) {
            throw new IllegalStateException("暂不支持未指定主表的 UPDATE 语句");
        }

        String tableName = update.getTable().getName();

        // 共享表没有租户列，不参与检查。
        if (tenantLineHandler.ignoreTable(tableName)) {
            return;
        }

        rejectMultiTableUpdate(update, tableName);
        rejectTenantColumnUpdate(update, tableName);
    }

    @Override
    protected void processDelete(
            Delete delete, int index, String sql, Object obj) {

        if (delete.getTable() == null) {
            throw new IllegalStateException("暂不支持未指定主表的 DELETE 语句");
        }

        String tableName = delete.getTable().getName();

        // 共享表没有租户列，不参与检查。
        if (tenantLineHandler.ignoreTable(tableName)) {
            return;
        }

        rejectMultiTableDelete(delete, tableName);
    }

    /** 拒绝带 JOIN 或 FROM 的多表更新，首版只放行单表更新。 */
    private void rejectMultiTableUpdate(Update update, String tableName) {
        boolean hasJoin = hasElements(update.getStartJoins())
                || hasElements(update.getJoins())
                || update.getFromItem() != null;

        if (hasJoin) {
            throw unsupported(tableName, "多表 UPDATE");
        }
    }

    /** 禁止在 UPDATE SET 子句中修改租户列。 */
    private void rejectTenantColumnUpdate(Update update, String tableName) {
        List<UpdateSet> updateSets = update.getUpdateSets();
        if (updateSets == null) {
            return;
        }

        for (UpdateSet updateSet : updateSets) {
            if (updateSet.getColumns() == null) {
                continue;
            }
            for (Column column : updateSet.getColumns()) {
                if (isTenantColumn(column)) {
                    throw new IllegalStateException(
                            "更新表 " + tableName
                                    + " 禁止修改 tenant_id，记录归属不可变更"
                    );
                }
            }
        }
    }

    /** 拒绝带 JOIN 或 USING 的多表删除，首版只放行单表删除。 */
    private void rejectMultiTableDelete(Delete delete, String tableName) {
        boolean hasMultiTable = hasElements(delete.getJoins())
                || hasElements(delete.getTables())
                || hasElements(delete.getUsingList())
                || hasElements(delete.getUsingFromItemList());

        if (hasMultiTable) {
            throw unsupported(tableName, "多表 DELETE");
        }
    }

    private boolean hasElements(List<?> list) {
        return list != null && !list.isEmpty();
    }

    /** 首版只放行 INSERT ... VALUES，其他形式容易误写其他租户。 */
    private void rejectUnsupportedInsertForm(
            Insert insert, String tableName) {

        Select select = insert.getSelect();

        if (select == null) {
            throw unsupported(tableName, "INSERT ... SET");
        }

        if (!(select instanceof Values)) {
            throw unsupported(tableName, "INSERT ... SELECT");
        }

        if (insert.isUseDuplicate()) {
            throw unsupported(tableName, "ON DUPLICATE KEY UPDATE");
        }
    }

    /** 必须写明列清单，且不能由业务显式指定租户列。 */
    private void rejectMissingOrExplicitTenantColumn(
            Insert insert, String tableName) {

        if (insert.getColumns() == null) {
            throw new IllegalStateException(
                    "写入表 " + tableName + " 必须显式列出列名"
            );
        }

        for (Column column : insert.getColumns()) {
            if (isTenantColumn(column)) {
                throw new IllegalStateException(
                        "写入表 " + tableName
                                + " 禁止显式指定 tenant_id，租户由服务端确定"
                );
            }
        }
    }

    /** 去掉反引号和双引号后，忽略大小写比较列名。 */
    private boolean isTenantColumn(Column column) {
        String name = column.getColumnName()
                .replace("`", "")
                .replace("\"", "");

        return TENANT_COLUMN.equalsIgnoreCase(name);
    }

    private IllegalStateException unsupported(
            String tableName, String form) {

        return new IllegalStateException(
                "写入表 " + tableName + " 暂不支持 " + form
        );
    }
}