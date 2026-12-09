package com.example.agent.business.tenant.web;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 登录前确定可信租户的扩展点。
 */
public interface LoginTenantResolver {

    String resolve(HttpServletRequest request);
}