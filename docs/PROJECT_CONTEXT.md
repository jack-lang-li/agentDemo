# 项目全貌与历史决策

基线为 `spring-agent-learning` 的 `dev_20261108` 分支，提交 `0ccc94a`（含 T1/T2/T3，当前工作树已落地阶段一多轮聊天会话、消息与工具轨迹持久化及 Flyway V7）。2026-12-10 核对工作树及 `docs/migration/` 的全部内容，共一份草稿。本文的现状以当前基线的源码、配置、迁移和测试为准，方案依据见迁移草稿及下文 ADR。[迁移草稿](migration/chat_1.md)

## 业务与模块

项目从自建 Java Agent 的模型接入、工具调用和编排学习起步，现已把本地账号、统一租户作用域、租户内 RBAC 和本人业务数据查询接入同一条链路。当前已交付场景是让登录用户通过自然语言查询自己的订单及其最新物流，另有 Dify Workflow 聊天入口；长期演进方向已确立为**多租户「智能电商履约与售后风控中台」（C 端自助售后 Agent + B 端客服/风控坐席 Copilot 工作台）**，后端沿“模块化单体（`business-service`）+ 独立内部模型网关（`llm-service`）”渐进拓展。业务服务在 8080，本地装配模型客户端。8081 的模型服务独立启动，目前只暴露健康和应用信息。[父 POM](../pom.xml)

| 模块 | 当前职责与入口 | 直接依赖的内部模块 |
| --- | --- | --- |
| `common-core` | 公共身份类型 `CallerContext(tenantId, callerType, callerId)`。类型可表达应用主体，当前聊天要求 `USER`。[CallerContext](../common-core/src/main/java/com/example/agent/common/core/context/CallerContext.java) | 无 |
| `common-web` | 输出并刷新 SSE 事件。[SseWriter](../common-web/src/main/java/com/example/agent/common/web/sse/SseWriter.java) | 无 |
| `llm-api` | 单次生成、流式回调、模型输入和工具调用契约。[ModelClient](../llm-api/src/main/java/com/example/agent/llm/api/ModelClient.java) | 无 |
| `llm-client` | 远程调用边界，目前仅有包说明。[包说明](../llm-client/src/main/java/com/example/agent/llm/client/package-info.java) | `llm-api` |
| `agent-core` | 通用 Agent 循环、按请求注册工具、校验及执行。[DefaultAgentRunner](../agent-core/src/main/java/com/example/agent/agent/DefaultAgentRunner.java) · [工具执行](../agent-core/src/main/java/com/example/agent/agent/tool/ToolCallExecutor.java) | `llm-api` |
| `llm-provider-responses` | Responses HTTP 传输、编解码、上游 SSE 解析和显式装配。[协议代码](../llm-provider-responses/src/main/java/com/example/agent/llm/provider/responses/) | `llm-api` |
| `llm-service` | 模型服务启动入口，独立装配 Responses。[LlmServiceApplication](../llm-service/src/main/java/com/example/agent/llm/service/LlmServiceApplication.java) · [配置](../llm-service/src/main/resources/application.yml) | `llm-api`、`llm-provider-responses` |
| `business-service` | 聊天、身份、租户作用域、权限、订单、物流和 Dify。[BusinessServiceApplication](../business-service/src/main/java/com/example/agent/business/BusinessServiceApplication.java) · [配置](../business-service/src/main/resources/application.yml) · [业务源目录](../business-service/src/main/java/com/example/agent/business/) | `common-core`、`common-web`、`llm-api`、`agent-core`、`llm-provider-responses` |

## 接口与数据流

### 登录、会话与入口授权

- 同源客户端按 `GET /api/auth/csrf → POST /api/auth/login → GET /api/auth/csrf → GET /api/auth/me` 建立登录态。登录 POST 使用表单 `username/password`，携带 Cookie 和 CSRF 响应给定的 `headerName/token`。成功返回 204、更新 Session ID、写入 `AUTH_ESTABLISHED_AT` 时间戳并作废登录前的 CSRF 令牌。`/me` 返回 `CallerContext`。带有效 CSRF 的 `POST /api/auth/logout` 清认证、失效 Redis Session（同步清理用户索引）并删除 `JSESSIONID`，返回 204。会话由 Spring Session Redis（命名空间 `agent:business:session`、`indexed` 模式）集中存储，按 `tenantId:userId` 建索引，兼具 30 分钟空闲超时与 12 小时绝对最长登录时限（`SessionMaxLifetimeFilter`）；Redis 不可用时由外层 `SessionStorageExceptionFilter` 返回 503 `SESSION_SERVICE_UNAVAILABLE` 且零正文缓冲；集中撤销由 `SessionRevocationService` 提供按用户与按角色清理入口。[安全配置](../business-service/src/main/java/com/example/agent/business/security/config/BusinessSecurityConfiguration.java) · [会话安全包](../business-service/src/main/java/com/example/agent/business/security/session/) · [AuthController](../business-service/src/main/java/com/example/agent/business/identity/web/AuthController.java)
- 数据库认证在一个 `REPEATABLE_READ` 只读事务里先用部署租户及用户名取账号、内部用户及 BCrypt 哈希，再用租户及内部用户 ID 取启用角色的去重权限。用户与账号均须启用。无效凭证、未知或停用账号统一为 401 `LOGIN_FAILED`，认证数据源异常为 503 `AUTH_SERVICE_UNAVAILABLE`。权限快照随登录 Session 保存。[认证适配器](../business-service/src/main/java/com/example/agent/business/identity/adapter/persistence/DatabaseUserDetailsService.java) · [账号 Mapper](../business-service/src/main/resources/mapper/identity/LocalAccountMapper.xml)
- 两个聊天 POST 只接收业务字段 `message`，入口分别要求 `chat:agent:invoke` 和 `chat:workflow:invoke`。不带有效 CSRF 的 POST 可先得到 403 `CSRF_INVALID`，通过 CSRF 后未登录为 401 `UNAUTHENTICATED`，已登录但缺权限为 403 `FORBIDDEN`。未登记的普通请求默认拒绝。业务端健康公开，应用信息要求登录。[安全配置](../business-service/src/main/java/com/example/agent/business/security/config/BusinessSecurityConfiguration.java) · [认证集成测试](../business-service/src/test/java/com/example/agent/business/AuthenticationIntegrationTest.java)
- HTTP 入口在 `SecurityFilterChain` 的 `SecurityContextHolderFilter` 之后挂载 `TenantContextFilter`：已认证请求从 `AuthenticatedUser` 建立可信 `TenantScope`，未认证的 `POST /api/auth/login` 由 `ConfiguredLoginTenantResolver` 取 `app.security.tenant-id`，其余匿名入口不建立租户作用域；SSE 异步工作线程由 `StreamMvcConfig` 装配 `TenantTaskDecorator` 传递并在结束时清理租户作用域。[租户过滤器](../business-service/src/main/java/com/example/agent/business/tenant/web/TenantContextFilter.java) · [异步装饰器](../business-service/src/main/java/com/example/agent/business/tenant/async/TenantTaskDecorator.java)
- 前端位于同工作区独立目录 `C:/GPTproject/codeAgentApp`，核心入口为 `LoginView.vue`、`App.vue`、`useAuth.ts`、`src/api/auth.ts`、`src/api/http.ts`、`vite.config.ts`。通过同源 `/api`、`/actuator` 与 Vite 代理管理 Cookie Session + CSRF：401 清登录态，`CSRF_INVALID` 清旧令牌并用 `/me` 复查会话，普通 403 不清登录态，聊天请求失败不自动重放。[前端历史记录](migration/chat_1.md#1-已达成的功能与实现要点)

### 聊天、模型与工具

1. `ChatController` 在请求线程从 Spring Security 的主体和实际 authorities 构造不可变 `CallerAuthorization`，同步调用 `ChatConversationService.prepareTurn(...)` 完成本人会话校验或自动新建、最近已完成历史加载（默认 `app.chat.history.max-messages=20`）与本轮 `USER` 消息落库，把 `conversationId` 通过响应头 `X-Conversation-Id` 返回（传入不存在或他人会话在开流前直接返回 `404 CONVERSATION_NOT_FOUND`），并构造含历史消息的不可变 `ChatCommand`。`DefaultChatService` 经注册表选择执行器。SSE 工作线程收集正文与工具调用轨迹（`ToolTraceRecord`），成功落库后发 `done: {}`，失败或断连安全记录 `FAILED` 占位消息与已执行轨迹。另有 `ChatConversationController` 提供本人会话新建、列表与消息/轨迹详情接口（`POST/GET /api/chat/conversations`、`GET /api/chat/conversations/{conversationId}/messages`，`Cache-Control: no-store`）。[ChatController](../business-service/src/main/java/com/example/agent/business/chat/web/ChatController.java) · [ChatConversationController](../business-service/src/main/java/com/example/agent/business/chat/web/ChatConversationController.java) · [ChatConversationService](../business-service/src/main/java/com/example/agent/business/chat/application/ChatConversationService.java) · [AgentRequest](../agent-core/src/main/java/com/example/agent/agent/AgentRequest.java)
2. `POST /api/chat/chat` 走 `LocalAgentExecutor`。拥有 `order:query` 或 `logistics:query` 才会注册对应的 `query_order`、`query_logistics`。零工具仍可普通聊天。注册表限定当次工具，`AuthorizedAgentTool` 执行前复核并传递可信身份，应用服务再校验 USER 主体、权限及数据归属。模型只提供 `orderId` 或 `trackingNo`。[本地执行器](../business-service/src/main/java/com/example/agent/business/chat/execution/impl/LocalAgentExecutor.java) · [工具授权包装器](../business-service/src/main/java/com/example/agent/business/security/authorization/AuthorizedAgentTool.java)
3. `DefaultAgentRunner` 共用同步与流式循环，默认最多 5 次模型请求。Responses 适配器调用服务端配置的 `/v1/responses`，等待完整响应再执行工具。工具执行前检查当轮 `callId`、注册范围与 JSON 结构。已识别的工具业务入参异常作为结构化结果回传，协议、授权和运行异常按原链路传播。带原 `callId` 的工具结果和完整模型 output 进入下一轮，保留续接需要的 reasoning 等字段。最后一轮仍要求工具时直接按轮数耗尽处理。历史和工具只在本次请求内保存。[Agent 循环](../agent-core/src/main/java/com/example/agent/agent/DefaultAgentRunner.java) · [Responses 适配器](../llm-provider-responses/src/main/java/com/example/agent/llm/provider/responses/ResponsesModelClient.java)
4. SSE 是 POST 的 `text/event-stream`，前端按增量读取 `status`、`delta`、`done`、`error`。成功才发 `done`，上游提前断流或失败按错误处理。收到部分正文后的 HTTP 200 仍可能以 `error` 结束，连接写入失败向上传播。MVC 线程池核心 4、最大 8、队列 32，异步请求超时 5 分钟。[ChatController](../business-service/src/main/java/com/example/agent/business/chat/web/ChatController.java) · [StreamMvcConfig](../business-service/src/main/java/com/example/agent/business/web/StreamMvcConfig.java)
5. `POST /api/chat/dify` 走 `DifyWorkflowExecutor`，用内部用户 ID 作为 Dify 的 `user`，向已发布 Workflow 提交 `inputs.question` 并等待 blocking 结果。成功返回 `{"answer":"…"}`。输入校验或不可读取的请求体为 400，Dify 调用或工作流结果失败为 502。[DifyWorkflowClient](../business-service/src/main/java/com/example/agent/business/integration/dify/DifyWorkflowClient.java) · [全局异常处理](../business-service/src/main/java/com/example/agent/business/web/GlobalExceptionHandler.java)

### 数据结构与隔离

| 迁移 | 生效的数据约束 |
| --- | --- |
| V1 `iam_user` | `user_id` 是稳定主键，`(tenant_id, user_id)` 唯一并供租户内关系引用。 |
| V2 `iam_local_account` | 每个内部用户最多一个本地账号，`(tenant_id, username)` 唯一，外键同时校验租户与用户。 |
| V3 `iam_role`、`iam_permission`、`iam_user_role`、`iam_role_permission` | `iam_permission` 是全局目录。角色和两张关系表属于租户，租户内用户与角色关系使用复合外键。 |
| V4／V5 | 登记入口和工具权限码。角色授权由关系表维护。 |
| V6 `biz_order`、`biz_order_shipment` | 订单主键为 `(tenant_id, order_id)`，属主通过 `(tenant_id, owner_user_id)` 引用内部用户。运单主键为 `(tenant_id, tracking_no)`，`(tenant_id, order_id)` 唯一且引用订单。每个订单最多一个运单，运单保存位置和最新物流事件快照。 |
| V7 `biz_chat_conversation`、`biz_chat_message`、`biz_chat_tool_trace` | 聊天会话主键为 `(tenant_id, conversation_id)`，通过 `(tenant_id, owner_user_id)` 引用内部用户并限定 `channel_code IN ('local-agent', 'dify-workflow')`。消息表以 `(tenant_id, conversation_id, seq_no)` 保证会话内有序唯一。工具轨迹表通过复合外键同时关联会话与助手消息。三张表写入均由 T2 守卫审查、T1 插件自动补齐 `tenant_id`。 |

业务数据按当前租户和本人双重过滤。`TenantMybatisConfiguration` 在唯一 `MybatisPlusInterceptor` 中按顺序注册 `TenantWriteGuardInnerInterceptor` 与 `TenantLineInnerInterceptor`：写入操作先由守卫审查原始 SQL（拒绝显式指定或修改 `tenant_id`，首版拒绝 upsert、`INSERT ... SELECT`/`SET`、多表写与 `REPLACE INTO`），再由租户插件从 `TenantContext.requireTenantId()` 取值自动补齐 `tenant_id`（仅显式豁免全局表 `iam_permission`，新表默认受控）。订单与物流服务先用 `TenantContext.requireTenant(caller.tenantId())` 复核授权快照与执行作用域一致，再以 `(ownerUserId, orderId/trackingNo)` 两参数调用 Mapper；XML `WHERE` 已移除显式主表租户条件并保留归属及 JOIN 两侧租户相等约束。订单 `LEFT JOIN` 保留没有运单的订单（`carrier/trackingNo` 可空），物流 `INNER JOIN` 回查订单归属。不存在与不可见统一返回 `found=false` 和原查询编号。[租户 MyBatis 配置](../business-service/src/main/java/com/example/agent/business/tenant/config/TenantMybatisConfiguration.java) · [租户写入守卫](../business-service/src/main/java/com/example/agent/business/tenant/config/TenantWriteGuardInnerInterceptor.java) · [Flyway V1–V6](../business-service/src/main/resources/db/migration/mysql/) · [订单 Mapper](../business-service/src/main/resources/mapper/order/OrderQueryMapper.xml) · [物流 Mapper](../business-service/src/main/resources/mapper/logistics/LogisticsQueryMapper.xml)

## 架构决策记录

| ADR | 选择与取舍 |
| --- | --- |
| ADR-01 聊天策略与模型能力分层 | 应用服务通过稳定编码分派执行器，HTTP 入口可保留各自响应语义。自建 Agent 共享同步与流式循环，Dify 现阶段采用真实 blocking 接口。复用 `ModelClient` 只需一次调用，Agent 层才管理工具和续接。[执行策略](chat-executor-refactor.md) · [模型能力](model-capabilities-refactor.md) |
| ADR-02 多模块渐进拆分 | 抽出契约、Agent、Responses 普通库，两个 Boot 应用只扫描各自包并显式装配。过渡期业务本地使用 Responses，以保留现有链路和独立运行能力。远程契约与传输作为下一阶段，Java 工具实例及回调留在业务进程。[多模块决策](multi-module-refactor.md) |
| ADR-03 同源 Session 与分离的身份模型 | 同源 Vue 便于使用浏览器 Cookie、服务端会话撤销和 Spring Security 标准 CSRF。现已接入 Spring Session + Redis（`indexed` 模式，按 `tenantId:userId` 索引），采用 30 分钟空闲超时 + 12 小时绝对最长登录时限，授权快照由 `SessionRevocationService` 在账号/角色变更时集中失效。内部用户、密码账号和租户授权分别建模，使未来 SSO 能映射既有业务归属。认证 Session 与未来聊天历史分开建模。[会话安全包](../business-service/src/main/java/com/example/agent/business/security/session/) · [迁移草稿](migration/chat_1.md) |
| ADR-04 按请求授权并限定本人数据 | 入口、工具、数据三层使用各自规则。SSE 前捕获授权快照，业务工具包装器显式携带调用者，减少线程耦合与未授权工具曝光。首版查询范围已经选定为当前租户内本人，部门范围留待业务需求。[迁移草稿](migration/chat_1.md) |
| ADR-05 租户 SQL 拦截，分期落地 | 使用可信入口绑定 `TenantScope`，MyBatis-Plus `TenantLineInnerInterceptor` 处理 SQL 表、别名、JOIN、子查询与 UNION。第一期（T1：查询、安全链、SSE 作用域传递与默认表过滤）已在 `10668ca` 落地；第二期（T2：`TenantWriteGuardInnerInterceptor` 写入守卫与 `TenantTableConventionTest` 新表规范自检）已在 `79d0b9e` 落地，并随 V7 聊天三张业务写表完成真实 MySQL 写入自动补齐 `tenant_id` 验收。[T1–T2](PENDING_PLANS.md) |
| ADR-06 基础设施随场景接入 | MySQL 持续提供授权与业务数据。集中会话阶段用 Redis 和 Spring Session，即使仍为单实例。消息队列在逆向售后退款、物流拦截通知、超时升级等异步场景接入，并配套 Outbox、幂等、重试上限、失败补偿和一致性处理。[迁移草稿](migration/chat_1.md) |
| ADR-07 业务定位与模块化单体演进 | 确立向**多租户「智能电商履约与售后风控中台」**演进：复用现有正向订单/运单与 RBAC，循序拓展逆向售后状态机、写工具人机协同确认（HITL）、售后风控判责链、B 端坐席工单与多级数据范围、Outbox + MQ 异步解耦；`business-service` 保持模块化单体控制事务复杂度，`llm-service` 演进为独立内部 AI 模型网关（T4 + 配额限流审计）。[演进路线](PENDING_PLANS.md) |

## 运行与验证

- 构建和启动命令见根目录开发约束。`business-service` 的 `application-dev.yml` 从 `DB_URL/DB_USERNAME/DB_PASSWORD` 取数据库连接，从 `REDIS_HOST/REDIS_PORT/REDIS_PASSWORD/REDIS_DATABASE` 取 Redis 会话连接（云 Redis 禁用 `CONFIG` 命令时可设 `REDIS_CONFIGURE_ACTION=none`）。普通 `dev` 走数据库与 Redis，并用 `APP_TENANT_ID` 固定部署租户。`dev & dev-memory` 只切换到内存账号，使用 `APP_DEV_ALICE_PASSWORD/APP_DEV_BOB_PASSWORD`。测试由测试资源里的 `no-db-test` 隔离数据源、Flyway、Redis 和 Spring Session 自动装配，打包应用没有这份配置。运行回归时保留默认 classpath 配置搜索，确保能加载测试资源。数据库或 Redis 异常不会自动切换账号或会话来源。[开发配置](../business-service/src/main/resources/application-dev.yml) · [测试隔离配置](../business-service/src/test/resources/application-no-db-test.yml)
- 两个服务的模型密钥使用 `OPENAI_API_KEY`，配置的上游和模型为 DeepSeek Responses 及 `deepseek-flash`。更换 `provider` 标签本身不会切换协议实现。Dify 仅业务服务配置，需 `DIFY_API_KEY`，`DIFY_BASE_URL` 可覆写。模型与 Dify 的默认建连和读取超时为 10 秒及 90 秒。HTTP Session 固定 Cookie 名 `JSESSIONID`，默认空闲 30 分钟、绝对最长登录时限 12 小时（`app.security.session.max-lifetime`），`HttpOnly`、`SameSite=Lax`，HTTPS 部署设置 `SESSION_COOKIE_SECURE=true`。`LOG_FILE` 分进程设置，`APP_LOG_LEVEL` 控制应用包日志级别。[业务配置](../business-service/src/main/resources/application.yml) · [模型配置](../llm-service/src/main/resources/application.yml) · [运行命令](../AGENTS.md)
- 2026-12-10 在当前工作树（含多轮聊天会话/消息/工具轨迹持久化与 Flyway V7）运行全工程 `mvn clean verify`：**412 项测试全部通过**（`common-core` 9、`agent-core` 14、`llm-provider-responses` 27、`llm-service` 2、`business-service` 360），失败、错误、跳过均为 0，Maven Enforcer 模块边界检查全部通过。回归覆盖安全装配、Redis 集中会话与撤销、统一租户作用域与 SQL 读写守卫、V1–V7 新表规范自检、多轮历史编码、工具轨迹回调、本人会话接口与 404 防越权、工具权限与 SSE，并在真实 MySQL + Redis 完成登录会话、V7 建表及双通道对话/工具轨迹落库联调。[聊天会话服务测试](../business-service/src/test/java/com/example/agent/business/chat/application/ChatConversationServiceTest.java) · [聊天 Mapper 守卫测试](../business-service/src/test/java/com/example/agent/business/chat/adapter/persistence/mapper/ChatPersistenceMapperConfigurationTest.java) · [数据库认证集成测试](../business-service/src/test/java/com/example/agent/business/DatabaseAuthenticationIntegrationTest.java) · [原迁移基线](migration-test-baseline.json)

## 历史资料与当前实现的差异

| 历史记录 | 当前实现与交接依据 |
| --- | --- |
| README 和早期改造文档称「无登录」「`demo-user-1`」「订单物流为模拟数据」「`common-core` 只有包说明」。 | 这些属于历史快照。现在走数据库认证、入口及工具 RBAC、本人订单与物流查询，`common-core` 提供 `CallerContext`。内存开发账号仅在显式开发配置下使用。业务到模型的远程调用仍未接通。[README](../README.md) · [迁移草稿](migration/chat_1.md) |
| 早期文档或 V4 权限描述把工具授权写为未来工作，本机旧验证日志仍标记模拟工具待清理。 | V5、工具授权包装器及订单／物流服务已落地，生产工具直接调查询服务。旧注释与日志不决定当前进度。[权限常量](../business-service/src/main/java/com/example/agent/business/security/permission/BusinessPermissions.java) · [V5](../business-service/src/main/resources/db/migration/mysql/V5__seed_tool_permissions.sql) · [订单工具](../business-service/src/main/java/com/example/agent/business/order/tool/OrderTool.java) · [物流工具](../business-service/src/main/java/com/example/agent/business/logistics/tool/LogisticsTool.java) |
| 迁移草稿与 `0b50d67` 旧基线记录统一租户拦截方案 `T1`/`T2` 尚未在工程落地。 | `10668ca` 已完成 T1 全部 7 个租户核心类与查询过滤；当前工作树已补充 T2 写入守卫 `TenantWriteGuardInnerInterceptor` 及新表规范自检 `TenantTableConventionTest`。[租户目录](../business-service/src/main/java/com/example/agent/business/tenant/) · [待实施任务](PENDING_PLANS.md) |
| 多模块改造时记录 109 项测试，`0b50d67` 记录 300 项，`18b06d4` 记录 336 项，`79d0b9e` 记录 367 项，`0ccc94a` 记录 397 项，旧冒烟基线对匿名业务 POST 断言 400。 | 当前实测通过 412 项。业务 POST 缺 CSRF 时返回 403，通过 CSRF 后未登录返回 401，输入校验发生在鉴权通过后。[多模块基线](multi-module-refactor.md) · [认证集成测试](../business-service/src/test/java/com/example/agent/business/AuthenticationIntegrationTest.java) |

草稿目录只有一份来源，未发现草稿之间的方案冲突。代码已裁定的差异见上表，需进一步定口径的事项见[待实施任务](PENDING_PLANS.md)。

## 已知技术债与环境依赖

- `verify_migration.py` 的业务白名单漏了 POM 已放行的 `common-core`，本次复现脚本因此提前失败。`smoke_services.py` 沿用旧状态码，且未准备当前业务数据源与部署租户。两者是迁移期辅助，常规回归以 Maven 测试及约定手测为准。[依赖审计](../scripts/verify_migration.py) · [旧冒烟](../scripts/smoke_services.py)
- V1–V6 建表并登记权限。开发库要能登录和查询，还需同租户账号、角色、授权关系及归属样本。现有非空库若无 Flyway 历史需独立处理，启动无自动 baseline。保留已执行版本及历史表。[迁移 SQL](../business-service/src/main/resources/db/migration/mysql/) · [Flyway 配置](../business-service/src/main/resources/application.yml)
- 会话权限保持登录时的快照，可通过 `SessionRevocationService` 按用户或角色立即从 Redis 撤销，后续账号/角色管理接口落地时接入调用。退出或撤销使后续受保护请求立刻需要重新登录，但已开始的 SSE 仍持有当时的授权。上游调用的释放受读超时和连接状态影响，当前没有主动取消运行中的 SSE。[ChatController](../business-service/src/main/java/com/example/agent/business/chat/web/ChatController.java) · [集中撤销服务](../business-service/src/main/java/com/example/agent/business/security/session/SessionRevocationService.java)
- 同步客户端以 INFO 保存模型请求和响应原始正文，可能包含业务信息。Dify 失败日志也会记录上游错误文本。生产日志内容及保留策略尚待定。流式客户端保持无正文缓冲和整段日志拦截器。[模型日志拦截器](../llm-provider-responses/src/main/java/com/example/agent/llm/provider/responses/ModelHttpLoggingInterceptor.java) · [Dify 客户端](../business-service/src/main/java/com/example/agent/business/integration/dify/DifyWorkflowClient.java)
