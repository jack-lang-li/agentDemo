package com.example.agent.business.security.session;

/**
 * 业务自定义 Session 属性名常量。
 */
public final class SessionAttributes {

    /** 认证成功建立的 UTC 毫秒时间戳，用于校验绝对最长登录时限。 */
    public static final String AUTH_ESTABLISHED_AT =
            "agent.security.authEstablishedAt";

    private SessionAttributes() {
    }
}
