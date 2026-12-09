# 待实施需求与既有方案

基线为 `dev_20261108` 的 `0b50d67`。任务状态以当前源码为准，方案来源为 [迁移草稿](migration/chat_1.md) 和 [多模块改造说明](multi-module-refactor.md)。T1 先于 T2 是既定分期。T3 排在 T4 前是本次交接按现有鉴权链路给出的优先顺序，两项没有实现依赖。现有接口、表结构和已交付能力见 [项目全貌](PROJECT_CONTEXT.md)。

下文业务 Java 路径相对于 `business-service/src/main/java/com/example/agent/business/`，业务资源相对于 `business-service/src/main/resources/`。

## T1 统一租户作用域与 SQL 自动过滤

**[未开始]** 下列七个类、JSQLParser 依赖、安全链和 SSE 接入均待落地。订单与物流 Mapper 仍显式传租户。独立预演用 MyBatis-Plus 3.5.18 和 JSQLParser 5.4 跑过 SQL 改写和上下文检查，本机记录为 `logs/tenant-foundation-preview.log`。真实 MySQL 验收在工程落地后进行。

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
- 同步 `OrderQueryServiceTest`、`LogisticsQueryServiceTest`、`BusinessDataMapperConfigurationTest`、`DatabaseAuthenticationIntegrationTest` 和受影响的装配测试。SSE 回归组合生产租户装饰器与首次 MockMvc 派发闩锁，结束后恢复原装饰器。工程内回归通过后由用户手测真实 MySQL。

## T2 租户写入约束与新表规范

**[未开始]** 写入原则和新表规则已定，具体组件、批量实现、特殊 SQL 支持范围和迁移脚本待设计。依赖 T1 的可信作用域。

- **目标** 让新增记录由服务端确定租户，防止普通更新移动记录归属，并把租户约束固化到后续业务表。
- **既定技术方案** 插入从当前作用域确定 `tenant_id`，显式给值时校验与作用域一致，普通更新禁止改租户列。覆盖 MyBatis-Plus 实体与 Wrapper、Mapper 手写 SQL、批量操作和 upsert。自动填充只负责默认值，写约束须校验显式值。查询插件在 INSERT 已含租户列时可跳过追加，不能依赖其自动校验。
- **涉及文件与表** T1 的 `TenantMybatisConfiguration`、业务写入约束组件、后续写入实体及 Mapper、专门回归测试。新增租户表用 `tenant_id NOT NULL`、租户内唯一键或索引及带租户的复合外键。以 `biz_order`、`biz_order_shipment` 的约束为参考。共享表豁免显式审查。若需调整结构，追加新的 Flyway 版本。
- **边界与验收** 无作用域、显式错租户、尝试修改租户列必须拒绝。批量操作覆盖整批租户一致性与失败行为。支持的 upsert 验证唯一键冲突不会更新其他租户的记录，明确拒绝未支持的写入形式。保留现有查询和隔离回归，再手测实际写 SQL。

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
| T1 | 统一 SQL 拦截和本人范围已经定稿。落地时核对现有 `APP_TENANT_ID` 与已有租户值是否符合草稿的字符集和长度。若发现不兼容值，确认是迁移存量还是调整规则。 |
| T2 | 确认首版放行的特殊和批量写入语法、upsert 支持范围及相应失败行为，再定组件和脚本。 |
| T3 | 确认哪些变更让哪些 Session 失效、最长登录时限、Redis 故障行为及现存 Cookie／会话的切换策略。 |
| T4 | 确认跨服务 DTO 及流式传输和取消契约、服务身份凭证及内部路由。 |

## 草稿中尚未定方案的方向

- **身份和管理** 账号、角色、授权管理接口，权限驱动的前端入口展示，甲方 SSO、员工组织同步。单实例多租户登录需同时调整 `LoginTenantResolver` 及数据库认证查询，可信租户来源仍待确定。
- **会话和数据范围** 聊天持久化及会话／消息归属、部门范围、运行中 SSE 取消。
- **运行保障** 登录限流、模型调用频率和并发限制、安全审计、TLS 与反向代理部署验收。
- **异步与通知** 邮件短信适配。出现异步通知、同步或重试需求时再引入消息队列，并设计幂等、重试上限、失败补偿和一致性。

上述方向等待具体业务范围及验收口径。来源为 [迁移草稿](migration/chat_1.md)。
