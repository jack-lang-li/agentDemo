package com.example.agent.business.security.session;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 会话安全策略配置。
 */
@Component
@ConfigurationProperties(prefix = "app.security.session")
public class SessionSecurityProperties {

    /** 绝对最长登录时限，超过后即使一直活跃也强制重新登录。 */
    private Duration maxLifetime = Duration.ofHours(12);

    public Duration getMaxLifetime() {
        return maxLifetime;
    }

    public void setMaxLifetime(Duration maxLifetime) {
        if (maxLifetime == null
                || maxLifetime.isZero()
                || maxLifetime.isNegative()) {
            throw new IllegalArgumentException(
                    "app.security.session.max-lifetime 必须大于 0"
            );
        }
        this.maxLifetime = maxLifetime;
    }
}