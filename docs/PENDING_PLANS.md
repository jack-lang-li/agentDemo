# 待实施需求与既有方案

基线为 `dev_20261108` 的 `18b06d4`（含 `10668ca` 落地 T1）。任务状态以当前源码与实测结果为准，历史方案来源为 [迁移草稿](migration/chat_1.md) 和 [多模块改造说明](multi-module-refactor.md)，长期演进主线已确立为**多租户「智能电商履约与售后风控中台」**。现有接口、表结构和已交付能力见 [项目全貌](PROJECT_CONTEXT.md)。

下文业务 Java 路径相对于 `business-service/src/main/java/com/example/agent/business/`，业务资源相对于 `business-service/src/main/resources/`。

## 系统演进总路线：多租户智能电商履约与售后风控中台

在既有“多租户 + RBAC + 正向订单/运单 + 自建 Agent SSE / Dify 双通道”底座上，按**模块化单体（`business-service`）+ 独立内部模型网关（`llm-service`）**分四阶段循序推进。所有高阶技术特性均由真实逆向交易、资损防护与多角色协同痛点驱动：

| 阶段 | 核心业务与能力进件 | 承载的核心工程难点 | 关联近期任务 |
| --- | --- | --- | --- |
| **阶段一：多租户读写闭环与会话底座** | 真实 MySQL 验收查询隔离；落地写入租户约束；多轮聊天会话/消息/工具轨迹持久化；集中会话与能力发现契约。 | **多租户读写防越权**、Session 即时授权撤销、前后端权限契约对齐。 | **T1 收尾 → T2 → T3**（及会话持久化、跨端 D1/D2） |
| **阶段二：正向订单扩展与逆向售后（HITL）** | 扩充订单明细/金额/签收状态机与物流轨迹；新增售后域（仅退款/退货退款/改地址）；实现 **Agent 写工具两阶段确认（预检提案 → 用户确认 → 落库）**。 | **幂等**（一次性 `confirmToken` + 唯一约束防双倍退款）、**并发**（订单级 Redis 分布式锁 + 状态机乐观锁防“钱退货发”与拆单退穿）。 | 阶段二专项立项（按规范先定类/表/步骤） |
| **阶段三：风控判责、B 端坐席工单与异步解耦** | 售后风控规则链（时效、物流签收交叉核验、高频退货拦截）；争议单转客服工单与主管特批；打通 Dify 售后政策 RAG；退款与通知异步化。 | **风控**（自动秒退 vs 人工兜底博弈）、**多层数据权限**（本人 / 坐席分配 / 部门主管）、**异步与解耦**（Transactional Outbox + MQ + 指数退避重试 + 超时升级巡检）。 | 阶段三专项立项 |
| **阶段四：内部 AI 模型网关与治理** | `business-service` 切换远程调用 `8081` `llm-service`；补齐多模型路由、租户 Token 配额计量、并发限流与调用审计面板。 | **进程与慢 IO 解耦**（隔离模型长连接阻塞核心交易线程池）、服务间鉴权、流式增量透传与熔断限流。 | **T4** + 网关治理扩展 |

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

**[工程代码与回归测试已完成，待随首个真实业务写表（聊天持久化）完成 MySQL 写入手测]** 依赖 T1 的可信作用域与 `TenantLineHandler`，已落地 SQL 写入守卫与 Flyway 新表规范自动化自检，全工程 `mvn clean verify` 367 项测试全部通过。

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

**[未开始]** 已选 Redis + Spring Session。当前为本地 `HttpSession`，旧会话沿用既有授权快照，重新登录时检查账号状态及权限。撤销触发机制、接口和部署参数待设计。

- **目标** 支持多实例共享登录态和集中撤销，定义账号停用、授权变更、主动退出及最长登录时限对已有会话的效果。单实例阶段也接入会话存储。
- **既定技术方案** 依赖和配置落在 `business-service`。Spring Session 将会话存入 Redis，MySQL 继续提供身份与权限。Redis 只负责会话存储，停用和权限变更后的会话失效由业务策略触发。保留同源 Cookie、登录后 Session ID 更新及 CSRF 流程。
- **涉及文件与表** 业务 POM、`application*.yml`、`BusinessSecurityConfiguration`、`AuthController` 和认证集成测试。撤销根据 `iam_user`、`iam_local_account`、`iam_role` 和用户角色／角色权限关系定位受影响的会话。现阶段暂无确定的新增 MySQL 表、Redis 命名空间、撤销接口或事件实现。
- **边界与验收** 用独立 Redis 验证跨实例登录、`/me`、聊天及退出，验证认证主体、`CallerContext`、权限可正确序列化和恢复。按定稿规则验证停用及授权变更后旧 Session 失效、新登录读取新权限，以及空闲与最长有效期。覆盖 Redis 不可用、Cookie 清理及既有 CSRF 流程。运行中的 SSE 取消另有需求。

## T4 模型服务远程化

**[部分完成，已完成契约、Responses 适配库及独立启动骨架，待完成远程 HTTP 服务、客户端和业务切换]** 当前两个应用独立可启动，业务模型调用仍走本地装配，`llm-service` 只有 Actuator。

- **目标** 业务继续用 `ModelClient`，由独立模型服务承担上游请求。业务进程保留 Agent 循环、权限判断和 Java 工具执行。
- **既定技术方案** `llm-service` 暴露内部生成能力，`llm-client` 按既有 OpenFeign 方案接入远程 `ModelClient`，补齐超时、异常映射和服务间身份校验。协议明确后替换 `BusinessLocalModelConfiguration` 的本地注入，调整业务 POM 与 Enforcer 白名单，移除业务对 Responses 适配库的直接依赖。动态发现、配置中心和可观测性按部署需求接入。
- **涉及文件与表** `llm-api` 的 `ModelClient`、`ModelInput`、`ModelResult` 是应用契约。新增远程包落在 `llm-client`、`llm-service`，并影响两者 POM、服务配置、`LlmServiceWiringTest`、业务装配和协议测试。`ModelResult.outputItems` 含续接所需协议数据，仍待冻结 HTTP DTO。无已定数据库迁移。具体路由、Spring Cloud 版本和鉴权方式待定。
- **边界与验收** 工具实例、回调留在业务进程。同步和流式传输保留 callId、续接需要的 output 字段、增量及完成语义。真实增量需在上游结束前可见，异常、提前 EOF 和超时可追踪并正确传播。验收服务间拒绝未认证请求、单轮文本、完整工具续接及流式失败，覆盖原 `/api/chat/chat` 与 `/api/chat/dify`。OpenFeign 方案需明确流式传输与取消方式后再切换。

## 仍待确认的实施口径

| 任务 | 需要确认 |
| --- | --- |
| T1 收尾 | 代码已按 `[A-Za-z0-9_-]{1,64}` 校验 `tenantId`，已完成基础登录及本人订单 MySQL 联调；后续可顺手在 `DEBUG` 日志中复核改写 SQL 及无运单 `LEFT JOIN` 场景后正式归档。 |
| T2 收尾 | 首版写入约束口径已定稿并落地（放行单/多行 `INSERT ... VALUES`、单表 `UPDATE`/`DELETE`；拒绝显式 `tenant_id`、修改 `tenant_id`、upsert、`INSERT ... SELECT`/`SET`、多表写及 `REPLACE INTO`）。待首张业务写表（聊天持久化）落地时在真实 MySQL 补写 SQL 验收。 |
| T3 | 确认哪些变更让哪些 Session 失效、最长登录时限、Redis 故障行为及现存 Cookie／会话的切换策略。 |
| T4 | 确认跨服务 DTO 及流式传输和取消契约、服务身份凭证及内部路由。 |

## 后续阶段业务演进储备（按四阶段路线逐项细化立项）

以下方向已纳入上方**「多租户智能电商履约与售后风控中台」**总路线，进入对应阶段时再逐项冻结表结构、接口契约与验收口径：

- **阶段一扩展（会话与身份）**：多轮聊天会话表、消息表与工具调用轨迹表（受 T1/T2 租户约束保护）；前后端权限能力发现契约（联动前端 D1）；运行中 SSE 取消与后期账号/角色授权管理。
- **阶段二核心（正向订单扩展与逆向售后 HITL）**：订单明细/金额/状态机扩展、物流轨迹事件表；售后申请与资格预检服务；Agent 写工具两阶段确认协议（预检生成 `confirmToken` → 用户确认 → 订单级 Redis 分布式锁 + 乐观锁幂等落库）。
- **阶段三核心（风控、坐席工单与异步解耦）**：售后风控判责规则链（时效、签收状态核验、频次风控）；B 端客服工单流转、主管大额赔付特批及“本人 / 坐席 / 部门”多层数据权限；Dify 商家售后政策 RAG 工具集成；本地消息表（Outbox）+ MQ 异步退款/物流拦截通知与 SLA 超时巡检。
- **阶段四核心（AI 网关与运行保障）**：基于 T4 `llm-service` 扩展租户级 Token 配额与账单、模型/登录频率与并发限流、多模型降级路由、全链路安全审计及生产反向代理 TLS 验收。

历史背景来源见 [迁移草稿](migration/chat_1.md)。
