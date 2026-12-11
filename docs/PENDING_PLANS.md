# 待实施需求与既有方案

基线为 `dev_20261108` 分支（基于 `349fac8`，当前工作树已全面完成底座任务 **T1、T2、T3、阶段一多轮聊天持久化与 T4 模型服务远程化**，全工程 `mvn clean verify` 431 项测试全绿，双进程与前端真实联调通过）。任务状态以当前源码与实测结果为准，历史方案来源为 [迁移草稿](migration/chat_1.md) 和 [多模块改造说明](multi-module-refactor.md)，长期演进主线已确立为**多租户「智能电商履约与售后风控中台」**。现有接口、表结构和已交付能力见 [项目全貌](PROJECT_CONTEXT.md)。

下文业务 Java 路径相对于 `business-service/src/main/java/com/example/agent/business/`，业务资源相对于 `business-service/src/main/resources/`。

## 系统演进总路线：多租户智能电商履约与售后风控中台

在既有“多租户 + RBAC + 正向订单/运单 + 自建 Agent SSE / Dify 双通道”底座上，按**模块化单体（`business-service`）+ 独立内部模型网关（`llm-service`）**分四阶段循序推进。所有高阶技术特性均由真实逆向交易、资损防护与多角色协同痛点驱动：

| 阶段 | 核心业务与能力进件 | 承载的核心工程难点 | 关联近期任务 |
| --- | --- | --- | --- |
| **阶段一：多租户读写闭环与会话底座** | ✅ 已完成：T1 租户读过滤、T2 租户写约束、T3 Redis 集中会话、V7 多轮会话/消息/工具轨迹持久化（含前端联调）。 | **多租户读写防越权**、Session 即时授权撤销、多轮上下文持久化。 | **T1–T3 + 多轮持久化（已完成）** |
| **阶段二：正向订单扩展与逆向售后（HITL）** | 扩充订单明细/金额/签收状态机与物流轨迹；新增售后域（仅退款/退货退款/改地址）；实现 **Agent 写工具两阶段确认（预检提案 → 用户确认 → 落库）**。 | **幂等**（一次性 `confirmToken` + 唯一约束防双倍退款）、**并发**（订单级 Redis 分布式锁 + 状态机乐观锁防“钱退货发”与拆单退穿）。 | **下一站：阶段二专项立项** |
| **阶段三：风控判责、B 端坐席工单与异步解耦** | 售后风控规则链（时效、物流签收交叉核验、高频退货拦截）；争议单转客服工单与主管特批；打通 Dify 售后政策 RAG；退款与通知异步化。 | **风控**（自动秒退 vs 人工兜底博弈）、**多层数据权限**（本人 / 坐席分配 / 部门主管）、**异步与解耦**（Transactional Outbox + MQ + 指数退避重试 + 超时升级巡检）。 | 阶段三专项立项 |
| **阶段四：内部 AI 模型网关与治理** | ✅ 基础远程化（T4）已提前完成：`business-service` 已切换远程调用 `8081` `llm-service`；后续按需扩展多模型路由、租户 Token 配额计量、并发限流与调用审计面板。 | **进程与慢 IO 解耦**、服务间鉴权、流式增量透传与后续熔断限流治理。 | **T4（已完成）** + 后续网关治理扩展 |

> **推进纪律**：`T1–T4` 已有既定技术框架；后续阶段二至四的业务子项在动手前，均须严格按 `AGENTS.md` 规范先用中文列出涉及的表迁移、类、方法签名和实施步骤，经确认后再逐项转入实施。

## T1 统一租户作用域与 SQL 自动过滤

**[工程代码与回归测试已完成（`10668ca`），待真实 MySQL 手测验收收尾]** 下列七个核心类、JSQLParser 依赖、安全链过滤器、SSE 任务装饰器、订单/物流两参数 Mapper 及专项回归测试均已落地，全工程 `mvn test` 336 项测试全部通过。唯一剩余收尾项为在真实 MySQL 环境下核对 `APP_TENANT_ID` 与存量数据并完成登录与本人订单/物流手测。

**目标** 让已接入 MyBatis 的租户表默认受到 SQL 层隔离，减少 Mapper 漏加条件的风险。本人归属继续由业务层及查询约束。

**既定实现与新增文件** 放在业务包的 `tenant/` 下。

| 文件 | 实施内容 |
| --- | --- |
| `context/TenantContext.java` | 普通 `ThreadLocal<TenantScope>`。提供 `currentTenantIdOrNull()`、`requireTenantId()`、`requireTenant(expectedTenantId)`、`validateTenantId()`。缺失与错配拒绝，租户 ID 校验 `[A-Za-z0-9_-]{1,64}`。 |
| `context/TenantScope.java` | `AutoCloseable` 与 `open(tenantId)`。同租户可嵌套，禁止切租。创建线程按嵌套顺序关闭，恢复外层或 `ThreadLocal.remove()`。 |
| `web/LoginTenantResolver.java` | 定义 `resolve(HttpServletRequest)`，用于登录前可信解析。 |
| `web/ConfiguredLoginTenantResolver.java` | 读取并校验 `app.security.tenant-id`，返回当前部署租户。 |
| `web/TenantContextFilter.java` | 使用 `OncePerRequestFilter` 包裹下游。已认证从 `AuthenticatedUser` 取租户，未认证的登录 POST 使用解析器，其他匿名入口允许无作用域。拒绝不支持的认证主体和遗留入口上下文，异常也清理。 |
| `async/TenantTaskDecorator.java` | 提交时捕获租户字符串，执行时建立作用域并清理。无租户任务隔离工作线程上的其他租户，同线程嵌套恢复外层。用户、权限继续走 `ChatCommand`。 |
| `config/TenantMybatisConfiguration.java` | 一个 `MybatisPlusInterceptor` 包含 `TenantLineInnerInterceptor`。`TenantLineHandler` 用 `new StringValue(TenantContext.requireTenantId())`，租户列 `tenant_id`。按规范化表名仅显式豁免 `iam_permission`，其他新业务表默认过滤。 |

**现有文件与表**

| 位置 | 改动 |
| --- | --- |
| 根 `pom.xml` 与 `business-service/pom.xml` | 父 POM 的 `dependencyManagement` 管理 `com.baomidou:mybatis-plus-jsqlparser`，与 `mybatis-plus.version` 对齐，业务模块显式引入。 |
| `security/config/BusinessSecurityConfiguration.java` | 注入 `LoginTenantResolver`。在 SecurityFilterChain 里用 `addFilterAfter(new TenantContextFilter(resolver), SecurityContextHolderFilter.class)`。此时 Session 认证上下文可读，登录过滤器尚未查库。禁止把过滤器另注册成组件或 Servlet Bean。 |
| `web/StreamMvcConfig.java` | 构造注入 `TenantTaskDecorator`，在现有无参 `chatStreamExecutor()` 内设置装饰器，沿用现有 MVC 异步装配。 |
| `order/adapter/persistence/mapper/OrderQueryMapper.java`、`logistics/adapter/persistence/mapper/LogisticsQueryMapper.java` | 将签名改为两个参数，移除当前租户参数，保留 `ownerUserId` 和 `orderId` 或 `trackingNo`。 |
| `order/application/OrderQueryService.java`、`logistics/application/LogisticsQueryService.java` | 现有权限校验后调用 `TenantContext.requireTenant(caller.tenantId())`，再以两参数调用 Mapper。 |
| `mapper/order/OrderQueryMapper.xml`、`mapper/logistics/LogisticsQueryMapper.xml` | 只移除 `WHERE` 中显式主表租户条件，保留归属、业务编号、JOIN 两侧租户相等、原返回字段及 `useCache="false"`。覆盖 `biz_order`、`biz_order_shipment`。 |
| `DatabaseUserDetailsService`、`mapper/identity/LocalAccountMapper.xml` | 登录继续使用 `APP_TENANT_ID`，保留现有显式租户 SQL 和校验，同时接受插件过滤。沿用 V1–V6，当前阶段无需新迁移或前端协议变更。 |

**边界与验收**

- 可信非 HTTP 入口在进入事务或 Mapper 前用 `try-with-resources` 开作用域。新线程池接任务装饰器。拒绝透传客户端租户头或参数、使用可继承线程变量、在作用域或事务内切租、解析失败时执行原 SQL。直接 JDBC 属旁路，须单独落实租户约束。
- 用实际改写验证 Mapper XML、注解 SQL、MyBatis-Plus 常规方法及 Wrapper。复杂 SQL 使用明确别名与标准 JOIN，并验证子查询、UNION、共享表豁免和新表默认过滤。缺失或错配租户必须在访问租户表前失败。
- 验证登录和 SSE 取得正确租户，异常及线程复用后无残留。同租户嵌套能恢复外层，授权快照和 SQL 租户始终一致。覆盖跨租户同编号、同租户他人数据、无运单的 `LEFT JOIN`、原权限及响应契约。
- 已完成 `TenantContextTest`、`TenantContextFilterTest`、`TenantTaskDecoratorTest`、`TenantMybatisConfigurationTest` 以及 `OrderQueryServiceTest`、`LogisticsQueryServiceTest`、`BusinessDataMapperConfigurationTest`、`DatabaseAuthenticationIntegrationTest`、`BusinessServiceWiringTest`、`ChatIntegrationTest`、`AuthenticationIntegrationTest` 同步与回归（336 项全绿）。待用户手测真实 MySQL 后正式归档 T1。

## T2 租户写入约束与新表规范

**[已完成（含 V7 聊天写表真实 MySQL 写入验收）]** 依赖 T1 的可信作用域与 `TenantLineHandler`，已落地 SQL 写入守卫与 Flyway 新表规范自动化自检，并已随 V7 三张聊天业务写表在真实 MySQL 完成租户自动补齐实机验收。

- **目标** 让新增记录的租户完全由服务端作用域决定，禁止普通更新篡改记录所属租户，并将新表租户结构约束固化到持续回归中。
- **已落地实现与口径**
  - `tenant/config/TenantWriteGuardInnerInterceptor.java`：在 `Executor.update` 阶段审查业务原始写 SQL（只检查不改写），复用同一个 `TenantLineHandler.ignoreTable` 豁免共享表 `iam_permission`。
  - **已确认口径**：① `INSERT` 必须显式列出列名且禁止包含 `tenant_id`（租户由服务端插件统一补齐），放行单行及多行 `VALUES` 批量插入；② 禁止 `UPDATE ... SET tenant_id = ...` 篡改归属，放行标准单表 `UPDATE` 与单表 `DELETE`；③ 首版明确拒绝 `ON DUPLICATE KEY UPDATE`（upsert）、`INSERT ... SELECT`、`INSERT ... SET`、多表 `UPDATE`/`DELETE` 以及 `REPLACE INTO` 等未覆盖写入语句类型；④ 非法 SQL 解析失败时直接报错，不回退放行。
  - `tenant/config/TenantMybatisConfiguration.java`：在唯一 `MybatisPlusInterceptor` 中将 `TenantWriteGuardInnerInterceptor` 注册在 `TenantLineInnerInterceptor` 之前，确保先审原始 SQL、再由租户插件补齐 `tenant_id`（缺少作用域时由租户插件明确拒绝）。
- **验证与新表规范自检**
  - `TenantWriteGuardInnerInterceptorTest`（30 项）覆盖全部 INSERT/UPDATE/DELETE/REPLACE/共享表规则、`beforeUpdate` 入口及与 `TenantLineInnerInterceptor` 的串联补齐与缺作用域拒绝。
  - `TenantMybatisConfigurationTest` 与 `BusinessServiceWiringTest` 校验容器内 2 个内部拦截器的装配与顺序。
  - `TenantTableConventionTest` 自动扫描 `db/migration/mysql/V*.sql`，强制每张非共享表具备 `tenant_id VARCHAR(...) NOT NULL`、以 `tenant_id` 开头的主键或唯一键，以及指向非共享表时带 `tenant_id` 的复合外键。当前尚无业务写表，真实 MySQL 写入手测将在后续“聊天会话持久化”落地首张写表时同步完成。

## T3 Redis 集中会话与授权撤销

**[工程代码、回归测试与服务器 Redis 联调已完成]** 已在 `business-service` 接入 Spring Data Redis + Spring Session Redis（`indexed` 模式），完成按“租户 + 内部用户 ID”索引、12 小时绝对最长登录时限、Redis 故障 503 兜底以及按用户/按角色集中撤销底座。全工程 `mvn clean verify` 397 项测试全部通过，并已在服务器真实 Redis 验收会话落库、`tenantId:userId` 索引建立与退出同步清除。

- **目标** 支持多实例共享登录态和集中撤销，补齐绝对最长登录时限与 Redis 故障明确失败，为后续后台账号/角色管理接口提供即时踢下线底座。
- **已落地实现与口径**
  - **依赖与配置**：`business-service/pom.xml` 引入 `spring-boot-starter-data-redis` 与 `spring-session-data-redis`（版本由 Spring Boot 3.5.16 统一管理）。`application.yml` 固定 `server.servlet.session.cookie.name=JSESSIONID`，配置命名空间 `agent:business:session`、`repository-type=indexed`、`configure-action=${REDIS_CONFIGURE_ACTION:notify_keyspace_events}` 与 `app.security.session.max-lifetime=12h`；`application-dev.yml` 通过 `REDIS_HOST`/`REDIS_PORT`/`REDIS_PASSWORD`/`REDIS_DATABASE` 环境变量连接 Redis。测试隔离配置 `application-no-db-test.yml` 排除 Redis 与 Session 自动装配，保持离线回归。
  - **会话安全与索引组件（`security/session/`）**：
    - `SessionAttributes`、`SessionSecurityProperties`、`SessionPrincipalKey`、`TenantUserIndexResolver`（以 `tenantId:userId` 替代默认用户名写入 `PRINCIPAL_NAME_INDEX_NAME` 索引，避免跨租户同名冲突）。
    - `SessionMaxLifetimeFilter`（挂载于 `SecurityContextHolderFilter` 之后、`TenantContextFilter` 之前；登录成功在 `BusinessSecurityConfiguration` 写入 `AUTH_ESTABLISHED_AT`，超期立即失效 Session、清认证并返回 `401 UNAUTHENTICATED`，不误报 `403 CSRF_INVALID`）。
    - `SessionStorageExceptionFilter`（通过 `BusinessSessionConfiguration` 注册在 `SessionRepositoryFilter.DEFAULT_ORDER - 1`，仅拦 `DispatcherType.REQUEST` 且零正文缓冲；精准识别 Redis/Lettuce 故障返回 `503 SESSION_SERVICE_UNAVAILABLE`，不误伤 MySQL 异常、不泄露内部地址）。
    - `SessionRevocationService`（`@ConditionalOnBean(FindByIndexNameSessionRepository.class)`，提供 `revokeByUser` 与 `revokeByRole`；后者先执行 `TenantContext.requireTenant` 再经 `LocalAccountMapper.findUserIdsByRole` 查询 `iam_user_role` 批量踢下线，复用 V3 `idx_iam_user_role_tenant_role` 索引，无新增 MySQL 迁移）。
- **验证** 新增 `TenantUserIndexResolverTest`、`SessionSerializationTest`、`SessionMaxLifetimeFilterTest`、`SessionStorageExceptionFilterTest`、`SessionRevocationServiceTest`，并同步 `BusinessServiceWiringTest`、`DatabaseAuthenticationIntegrationTest`、`LocalAccountMapperConfigurationTest`（全工程 397 项全绿）。服务器真实 Redis 已验收 `agent:business:session:index:...:tenantId:userId` 落库与退出清除。运行中 SSE 的中途取消仍属后续独立需求。

## 阶段一收官：多轮聊天会话、消息与工具轨迹持久化

**[全栈代码、回归测试与真实 MySQL/浏览器联调已完成]** 落地项目首批真实业务写表（Flyway `V7`），同步完成 T2 写入守卫的真实 MySQL 写入验收，前端 `codeAgentApp` 已同步完成历史会话列表、新建/切换会话、刷新恢复与折叠工具轨迹展示联调。

- **纯契约与通用 Agent 扩展（零 Spring、向后兼容）**：`llm-api` 新增 `ConversationMessage` 并扩展 `ModelInput.history`；`llm-provider-responses` 的 `ResponsesModelCodec` 将历史消息编码在 `systemPrompt` 与当前问题之间；`agent-core` 新增 `ToolTraceRecord`，扩展 `AgentRequest.history` 及 `ToolCallExecutor`/`AgentRunner`/`DefaultAgentRunner` 工具轨迹回调重载。
- **表结构与持久化（Flyway V7）**：新增 `V7__create_chat_conversation_tables.sql` 创建 `biz_chat_conversation`、`biz_chat_message`、`biz_chat_tool_trace`（均含 `tenant_id NOT NULL`、租户前缀主键及带 `tenant_id` 复合外键，自动通过 `TenantTableConventionTest`）。`ChatConversationMapper` 与 `ChatMessageMapper` 全部写入不显式指定 `tenant_id`，查询均加 `owner_user_id` 本人归属过滤。
- **服务、接口与安全边界**：`ChatConversationService` 提供新建、本人列表、本人详情（含按助手消息分组的工具轨迹）、轮次准备（校验/自动建会话 → 读最近 20 条 `COMPLETED` 历史 → 写 `USER` 消息）与完成/失败落库（`FAILED` 不污染下轮记忆但保留工具审计）。`ChatController` 在请求线程完成准备并通过响应头 `X-Conversation-Id` 返回，保留 SSE `status/delta/done:{}/error` 与 Dify 502 原契约。新增 `ChatConversationController`（`POST/GET /api/chat/conversations`、`GET /api/chat/conversations/{conversationId}/messages`，响应 `Cache-Control: no-store`），在 `BusinessSecurityConfiguration` 显式登记权限并在 `GlobalExceptionHandler` 将 `ConversationNotFoundException` 映射为 `404 CONVERSATION_NOT_FOUND`。
- **实机验证**：真实 MySQL 已验收 V7 迁移、`alice`（`local-agent`）与 `bob`（`dify-workflow`）各自会话/消息与 `query_order`/`query_logistics` 工具轨迹自动补齐 `tenant_id` 落库。下一步在前端 `codeAgentApp` 接入历史会话栏、新建/切换会话及工具轨迹展示。

## T4 模型服务远程化

**[已完成（含双进程真机流式、多轮与容错验收）]** `business-service`（8080）已彻底摘除 `llm-provider-responses` 依赖与 `OPENAI_API_KEY`，改为经 `llm-client` 远程调用 `llm-service`（8081）；全工程 `mvn clean verify` **431 项测试全部通过**，全部 9 个模块 Enforcer 校验通过。

- **已落地实现与口径**
  - **跨服务内部协议（`llm-api/protocol/`）**：新增 `LlmInternalProtocol`、`ModelGenerateRequest`、`ModelGenerateResponse`、`ModelTurnPayload`、`ConversationMessagePayload`、`ModelStreamDeltaEvent`、`ModelStreamErrorEvent`（纯 Java + Jackson，零 Spring，`outputItems` 深拷贝保护）。
  - **模型网关服务端（`llm-service`）**：引入 `common-web` 复用 `SseWriter`；新增 `LlmInternalAuthProperties`、`InternalTokenFilter`（仅拦 `/internal/*` 的 `REQUEST` 派发，`MessageDigest.isEqual` 常量时间比对 `X-Internal-Token`，缺失/错误返回 401 `INTERNAL_UNAUTHORIZED`）、`LlmWebConfiguration`（独立有界 `llmStreamExecutor` + 5 分钟异步超时）、`InternalModelController`（`POST /internal/v1/model/generate` JSON 与 `POST /internal/v1/model/generate/stream` 三事件 SSE `delta`/`completed`/`error`）及局部 `LlmExceptionHandler`（400/502 脱敏，不影响未知路径 404）。
  - **远程客户端（`llm-client`）**：采用 Spring 原生 `RestClient` 同步与无缓冲流式双客户端（替代 OpenFeign 避免重型 Spring Cloud 依赖及流式缓冲问题）；新增 `LlmClientProperties`、`RemoteModelCallException`、`RemoteModelStreamReader`（UTF-8 逐行解析三事件、支持线程中断、提前 EOF 报错）、`RemoteModelClient`（携带 `X-Internal-Token`、`ProblemDetail` 解析且不吞没回调 `UncheckedIOException`）与 `LlmClientConfiguration`。
  - **业务服务切换（`business-service`）**：`pom.xml` 与 Enforcer 白名单将 `llm-provider-responses` 严格替换为 `llm-client`；`BusinessRemoteModelConfiguration` 替代 `BusinessLocalModelConfiguration`；`application.yml` 移除 `agent.model.*`，改为配置 `agent.llm.client.*`（`LLM_SERVICE_BASE_URL`、`LLM_INTERNAL_TOKEN`）。
- **验证**：新增 `ModelProtocolConversionTest`（5 项）、`InternalTokenFilterTest`（3 项）、`InternalModelControllerTest`（6 项）、`RemoteModelStreamReaderTest`（4 项）、`RemoteModelClientTest`（4 项）、`RemoteModelStreamingTransportTest`（1 项真实本机 TCP 首段提前到达）、`LlmClientConfigurationTest`（2 项），并同步 `LlmServiceWiringTest`、`BusinessServiceWiringTest`、`AgentRunnerProtocolTest` 及集成测试（全工程 431 项全绿）。双进程实机验收通过：`alice` 跨进程逐字流式与 `query_order`/`query_logistics` 工具续接、多轮 `history` 跨进程透传、无令牌 401 拦截、停掉 8081 容错不崩且 Dify 零影响。

## 仍待确认的实施口径

| 任务 | 状态 |
| --- | --- |
| T1 / T2 / T3 / 多轮持久化 / T4 | **全部底座任务已定稿、落地并完成真实环境验收。** |
| 阶段二立项（下一步） | 进入**正向订单扩展与逆向售后（HITL 二次确认）**前，按 `AGENTS.md` 规范先逐项确认 Flyway V8+ 表结构、状态机、分布式锁/幂等令牌契约及前后端确认卡片协议。 |

## 后续阶段业务演进储备（按四阶段路线逐项细化立项）

以下方向已纳入上方**「多租户智能电商履约与售后风控中台」**总路线，进入对应阶段时再逐项冻结表结构、接口契约与验收口径：

- **阶段一扩展（会话与身份）**：多轮聊天会话表、消息表与工具调用轨迹表（受 T1/T2 租户约束保护）；前后端权限能力发现契约（联动前端 D1）；运行中 SSE 取消与后期账号/角色授权管理。
- **阶段二核心（正向订单扩展与逆向售后 HITL）**：订单明细/金额/状态机扩展、物流轨迹事件表；售后申请与资格预检服务；Agent 写工具两阶段确认协议（预检生成 `confirmToken` → 用户确认 → 订单级 Redis 分布式锁 + 乐观锁幂等落库）。
- **阶段三核心（风控、坐席工单与异步解耦）**：售后风控判责规则链（时效、签收状态核验、频次风控）；B 端客服工单流转、主管大额赔付特批及“本人 / 坐席 / 部门”多层数据权限；Dify 商家售后政策 RAG 工具集成；本地消息表（Outbox）+ MQ 异步退款/物流拦截通知与 SLA 超时巡检。
- **阶段四核心（AI 网关与运行保障）**：基于 T4 `llm-service` 扩展租户级 Token 配额与账单、模型/登录频率与并发限流、多模型降级路由、全链路安全审计及生产反向代理 TLS 验收。

历史背景来源见 [迁移草稿](migration/chat_1.md)。
