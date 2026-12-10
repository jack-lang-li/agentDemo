package com.example.agent.business.security.session;

import com.example.agent.business.identity.adapter.persistence.mapper.LocalAccountMapper;
import com.example.agent.business.tenant.context.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 集中会话撤销服务。
 *
 * 账号停用、修改密码、角色停用或权限变更后调用本服务，
 * 立即从集中存储（Redis）删除受影响用户的全部会话，使其下一次请求强制重新认证。
 */
@Service
@ConditionalOnBean(FindByIndexNameSessionRepository.class)
public class SessionRevocationService {

    private static final Logger logger =
            LoggerFactory.getLogger(SessionRevocationService.class);

    private final FindByIndexNameSessionRepository<? extends Session> sessionRepository;
    private final LocalAccountMapper localAccountMapper;

    public SessionRevocationService(
            FindByIndexNameSessionRepository<? extends Session> sessionRepository,
            LocalAccountMapper localAccountMapper) {

        this.sessionRepository = Objects.requireNonNull(
                sessionRepository, "sessionRepository 不能为空"
        );
        this.localAccountMapper = Objects.requireNonNull(
                localAccountMapper, "localAccountMapper 不能为空"
        );
    }

    /** 撤销指定租户下某个用户的全部活跃会话，返回已删除的会话数量。 */
    public int revokeByUser(String tenantId, String userId) {
        String principalKey = SessionPrincipalKey.of(tenantId, userId);
        Map<String, ? extends Session> sessions =
                sessionRepository.findByPrincipalName(principalKey);

        if (sessions == null || sessions.isEmpty()) {
            return 0;
        }

        // 先复制会话 ID 列表再逐个删除，避免遍历视图时发生并发修改异常。
        List<String> sessionIds = new ArrayList<>(sessions.keySet());
        for (String sessionId : sessionIds) {
            sessionRepository.deleteById(sessionId);
        }

        int revokedCount = sessionIds.size();
        logger.info("已撤销用户会话：tenantId={}, userId={}, count={}",
                tenantId, userId, revokedCount);
        return revokedCount;
    }

    /**
     * 撤销指定租户下绑定某角色的全部用户会话，返回总计删除的会话数量。
     * 调用前必须已建立与目标租户一致的 TenantScope。
     */
    public int revokeByRole(String tenantId, String roleId) {
        String validTenantId = TenantContext.validateTenantId(tenantId);
        if (roleId == null || roleId.isBlank() || !roleId.equals(roleId.strip())) {
            throw new IllegalArgumentException("roleId 不能为空或包含首尾空白");
        }

        // 确保 SQL 自动过滤的租户作用域与目标撤销租户完全一致。
        TenantContext.requireTenant(validTenantId);

        List<String> userIds = localAccountMapper.findUserIdsByRole(roleId);
        if (userIds == null || userIds.isEmpty()) {
            return 0;
        }

        int totalRevoked = 0;
        for (String userId : userIds) {
            totalRevoked += revokeByUser(validTenantId, userId);
        }

        logger.info("已按角色撤销用户会话：tenantId={}, roleId={}, userCount={}, sessionCount={}",
                validTenantId, roleId, userIds.size(), totalRevoked);
        return totalRevoked;
    }
}