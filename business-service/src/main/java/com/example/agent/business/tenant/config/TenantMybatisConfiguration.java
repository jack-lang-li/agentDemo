package com.example.agent.business.tenant.config;

import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import com.example.agent.business.tenant.context.TenantContext;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.StringValue;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Locale;
import java.util.Set;

@Configuration(proxyBeanMethods = false)
public class TenantMybatisConfiguration {

    /**
     * 真正跨租户共享的全局表。
     * 其他表默认全部参与租户过滤。
     */
    private static final Set<String> SHARED_TABLES =
            Set.of("iam_permission");

    @Bean
    public TenantLineHandler tenantLineHandler() {
        return new TenantLineHandler() {

            @Override
            public Expression getTenantId() {
                return new StringValue(
                        TenantContext.requireTenantId()
                );
            }

            @Override
            public boolean ignoreTable(String tableName) {
                String cleaned = tableName.replace("`", "").replace("\"", "");
                int dot = cleaned.lastIndexOf('.');
                String normalized = (dot >= 0 ? cleaned.substring(dot + 1) : cleaned)
                        .toLowerCase(Locale.ROOT);
                return SHARED_TABLES.contains(normalized);
            }
        };
    }

    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor(
            TenantLineHandler handler) {

        MybatisPlusInterceptor interceptor =
                new MybatisPlusInterceptor();

        // 守卫必须在租户改写插件之前，确保审查的是业务原始 SQL。
        interceptor.addInnerInterceptor(
                new TenantWriteGuardInnerInterceptor(handler)
        );
        interceptor.addInnerInterceptor(
                new TenantLineInnerInterceptor(handler)
        );

        return interceptor;
    }
}