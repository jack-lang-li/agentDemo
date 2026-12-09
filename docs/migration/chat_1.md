# 1. 已达成的功能与实现要点

- **项目基线**：后端仓库 `spring-agent-learning`，当前核对的提交为 `0b50d67`。Java 17、Spring Boot 3.5.16、MySQL 8.0+、MyBatis-Plus 3.5.18 / MyBatis XML、Flyway。八个 Maven 模块为 `common-core`（纯公共类型）、`common-web`（公共 Web/SSE）、`llm-api`（模型契约）、`llm-client`（远程客户端边界）、`agent-core`（通用工具调用循环）、`llm-provider-responses`（Responses 协议）、`llm-service`（模型服务启动模块）、`business-service`（业务启动模块）。当前业务 Agent 经 `BusinessLocalModelConfiguration`、`AgentConfiguration` 使用本地 `ModelClient`；远程模型调用还未接通。
- **登录与会话**：`BusinessSecurityConfiguration` 使用 Spring Security 表单登录、BCrypt 和服务端 `HttpSession`。`POST /api/auth/login` 由安全过滤器处理，接收表单 `username/password`，成功为 204，并更新 Session ID。`AuthController` 提供 `GET /api/auth/csrf`（`headerName/token`）和已认证的 `GET /api/auth/me`（`CallerContext`）。`POST /api/auth/logout` 清除当前认证和 Session、删除 `JSESSIONID`，返回 204。会话为空闲 30 分钟超时，Cookie 为 HttpOnly、SameSite=Lax，生产 HTTPS 配置 `SESSION_COOKIE_SECURE=true`。错误含 `401 UNAUTHENTICATED/LOGIN_FAILED`、`403 CSRF_INVALID/FORBIDDEN`、`503 AUTH_SERVICE_UNAVAILABLE`，统一用 `ProblemDetail`。已开始的 SSE 不随当前会话退出自动停止。
- **前后端约定**：历史核对的前端仓库为 `C:/GPTproject/codeAgentApp`，主要文件为 `LoginView.vue`、`App.vue`、`useAuth.ts`、`src/api/auth.ts`、`src/api/http.ts`、`vite.config.ts`。使用同源 `/api` 和 Vite 代理，浏览器管理 Cookie。成功登录顺序为 `GET csrf → POST login → GET csrf → GET me`；登录后旧 CSRF 令牌失效。聊天 POST 发送 Cookie、CSRF 头和仅含 `message` 的请求体。遇到 401 清理登录态；遇到 `CSRF_INVALID` 清理令牌并用 `/me` 判断是否仍登录，原聊天请求不自动重发。用户已确认能在 Network 中看到登录请求。
- **数据库账号与 RBAC**：`DatabaseUserDetailsService`、`LocalAccountMapper.java/xml` 在同一 `REPEATABLE_READ` 只读事务中，先按配置租户与用户名查账号、用户及密码哈希，再按租户与内部用户 ID 查启用角色的去重权限。内部用户和账号均须启用；查不到、错误密码和停用统一作登录失败，数据源异常为 503。认证查询用 `#{...}` 参数绑定并禁用二级缓存。普通 `dev` 走数据库，`DevAccountConfiguration` 仅在 `dev & dev-memory` 同时激活时供开发或测试使用；数据库异常不切换到内存账号。部署租户为 `app.security.tenant-id`（`${APP_TENANT_ID}`）。
- **数据库迁移**：`business-service/src/main/resources/db/migration/mysql` 下已有 V1 至 V6。V1 `iam_user`，V2 `iam_local_account`，V3 `iam_role`、`iam_permission`、`iam_user_role`、`iam_role_permission`，V4 登记聊天权限，V5 登记工具权限（授权由角色关系分配），V6 建 `biz_order`、`biz_order_shipment`。除全局权限目录 `iam_permission`，业务和 IAM 数据均按租户区分；租户内关联使用包含 `tenant_id` 的外键或关联条件。订单主键 `(tenant_id, order_id)`，归属用户复合外键指向 `iam_user`。运单主键 `(tenant_id, tracking_no)`，`(tenant_id, order_id)` 唯一并引用订单，一个订单最多一个运单。
- **入口权限及身份传递**：`BusinessPermissions` 定义 `chat:agent:invoke`、`chat:workflow:invoke`，`BusinessSecurityConfiguration` 分别用于 Agent SSE `POST /api/chat/chat`、Dify JSON `POST /api/chat/dify`，未登记入口默认拒绝。公共模块 `CallerContext(tenantId, callerType, callerId)` 保存稳定身份；`AuthenticatedUser` 承载内部身份和权限，`SecurityContextCurrentCallerProvider` 以当前认证的实际 authorities 构造不可变 `CallerAuthorization`。 `ChatController` 在请求线程创建带授权快照的 `ChatCommand` 后才进入 `StreamingResponseBody`。权限变更影响新登录，旧 Session 保留登录时的权限快照。
- **工具权限及数据范围**：`LocalAgentExecutor` 给本次 Agent 任务按 `order:query`、`logistics:query` 注册获准的工具。零工具仍可普通聊天；未注册工具由通用 `ToolRegistry` 拒绝。`AuthorizedAgentTool` 执行前复核权限，向 `CallerAwareAgentTool` 传服务端授权；无授权的单参数入口直接失败。`OrderTool`、`LogisticsTool` 校验模型参数，调用 `OrderQueryService`、`LogisticsQueryService`。查询服务校验 USER 主体、权限和标识，只返回**当前租户内归属当前用户的订单及其物流**。Mapper 签名仍为 `(tenantId, ownerUserId, orderId/trackingNo)`，XML 显式过滤租户和归属，并在 JOIN 中使用租户与订单号。订单用 LEFT JOIN 保留未有运单的订单，`carrier/trackingNo` 可为 null；物流经 INNER JOIN 校验所属订单归属。无记录或不可见统一返回 `found=false` 与查询标识。早期固定数据工具方法在当前源码中已清理。
- **验收**：用户确认 alice 有、无工具权限两种场景通过，并确认本人订单数据范围改动通过。数据范围同步测试后，全工程 `mvn clean verify` 历史结果为 300 项，失败、错误、跳过均为 0，原基线保留；详见本机 `logs/data-scope-verification.json` 和 `logs/data-scope-test-sync-verify.log`（以实际保留的日志为准）。自动化覆盖真实 Spring Security/BCrypt、应用服务和 Mapper XML，使用 Mapper 模拟数据及外部客户端替身。真实 MySQL 验收由用户手测。

# 2. 明确确立的约束与红线

- **协作分工**：用户亲自修改 `main`、POM、配置和数据库迁移 SQL，AI 提供说明并先审查主代码，再同步各模块 `src/test`、运行构建和回归。已有类按「定位位置 → 改前片段 → 局部增删改 → 原因 → 验证」说明，禁止要求整类替换；新文件可给完整代码。每次做一个可单独验收的小节。Git 暂存、提交、推送由用户操作。
- **日常开发**：沿用 IDEA 启动按钮运行 `BusinessServiceApplication`、`LlmServiceApplication`，POM 变更后重新加载 Maven。 `scripts/verify_migration.py` 核对模块依赖、JAR 形态及迁移测试基线，`scripts/smoke_services.py` 临时启动打包服务检查健康；二者是多模块迁移验收辅助，功能改造无需例行维护或执行。旧 smoke 中对匿名聊天返回 400 的预期不适用于现有认证。Maven Enforcer 内部依赖白名单仍是正式边界；运行模块不可被其他模块当库依赖，业务安全、持久化和中间件放在业务模块。
- **兼容与鉴权**：保留 `/api/chat/chat` SSE、`/api/chat/dify` JSON 及现有前端协议。SSE 成功完成才发 `done`，失败按原错误传播处理。用户、租户、权限来自可信服务端身份；客户端请求和模型工具参数只提供业务数据。保留 CSRF、登录后的 Session ID 更新、接口默认拒绝，以及接口／工具／数据三层校验。扩展租户过滤时保留查询归属条件及复合 JOIN 条件。
- **数据库**：MySQL 8.0+，MyBatis-Plus 支持常规操作，MyBatis XML 支持复杂 SQL。Flyway 路径要是真实目录 `db/migration/mysql/`，配置在 `spring.flyway` 下，文件名使用 `Vn__描述.sql` 的双下划线。保留成功执行的迁移和 `flyway_schema_history`，改结构追加新版本。应用启动迁移启用校验，禁用 clean、自动 baseline 和 Spring SQL 初始化。凭证及连接配置通过环境变量传递，例如 `DB_URL`、`DB_USERNAME`、`DB_PASSWORD`、`APP_TENANT_ID`。SQL 中保存 BCrypt 哈希，不能把原密码写入脚本，也不能重新 encode 已保存的哈希。
- **验证**：用户用前端或 Postman 验收功能，真实 MySQL 沿用手测选择。AI 保留原有测试并验证实际变更，禁止通过放宽断言掩盖主代码问题。`application-no-db-test.yml` 隔离开发库和 Flyway。`DatabaseAuthenticationIntegrationTest` 的 SSE 测试用闩锁等首次 MockMvc 派发完成后再启动后台任务，防止并发读取响应头。接入生产租户装饰器后，测试须组合租户装饰器和闩锁，恢复原有装饰器，不能覆盖或清空生产装饰器。
- **基础设施选型**：以真实大型项目为目标，做到有实际需求的功能时同步接入合适中间件，并说明解决的问题、版本兼容、依赖归属、故障处理、部署与验证。Redis + Spring Session 在集中会话阶段接入，即使仍是单实例；消息队列留到异步通知、同步或重试场景，并配套幂等、重试上限、失败补偿和一致性设计。MySQL 持续作为授权数据来源。

# 3. 关键架构/设计决策（Why）

- **同源 Cookie + Session**：现有 Vue 前端通过同源代理，浏览器可直接管理会话凭证，服务端保存可撤销的认证状态，沿用 Spring Security 标准登录、退出和 CSRF 流程。当前采用空闲超时与服务端会话，未引入 JWT 颁发、刷新链路。认证会话与未来的聊天会话是两个数据模型。
- **身份、认证、授权分离**：稳定 `iam_user.user_id` 用于业务归属，本地账号独立存放密码哈希，未来甲方 SSO 可映射到相同内部身份。全局权限目录表达应用能力，角色和关系隶属租户。权限码用业务能力命名，替换 Dify 等供应方不必切换权限码。登录态保留权限快照便于每请求授权，及时撤销需单独实现。
- **按请求装配授权工具**：业务层拥有权限、归属和业务数据；通用 Agent 只处理当次注册的工具与执行流程。过滤工具定义减少未授权工具曝光，注册表和执行前校验兜底。授权快照在进入 SSE 前取得，避免工作线程依赖 HTTP `SecurityContextHolder`。数据范围首版经用户选定为本人，不扩展至部门或租户全量。数据库归属和复合关联条件阻止访问其他用户、其他租户记录。
- **统一租户隔离选 SQL 拦截器**：Spring AOP 对代理方法生效，适合方法级业务策略、审计等场景；单靠方法级切面无法可靠识别 SQL 中每张表、别名、JOIN 和子查询，也容易依赖注解或调用路径。确定由可信入口绑定租户，MyBatis-Plus 的 `TenantLineInnerInterceptor` 在执行层处理 Mapper SQL。新业务表默认过滤，共享表显式列举。租户条件与记录归属规则独立，后续部门等范围有需要再抽象数据权限策略。
- **渐进接入**：先把作用域、SSE 传递及订单、物流查询接入，覆盖当前链路后再约束租户写入和批量操作，最后固化新表约定。登录租户过渡期继续由服务端部署配置确定；未来单实例多租户登录时再替换解析方式并迁移数据库认证查询。

# 4. 已出方案但尚未实施的需求（重点）

### 4.1 统一租户作用域与 SQL 自动过滤

**当前状态：正式工程尚未开始。** 核对时七个新增类均不存在，POM 无 `mybatis-plus-jsqlparser`，安全过滤器链和 SSE 线程池未接入，订单与物流仍显式传租户。业务新增表和接口将持续增长，需要统一消除常规 Mapper 对当前租户的重复参数与查询条件。上次只给出了手工改造步骤，并用 MyBatis-Plus 3.5.18、JSQLParser 5.4 在独立目录编译和验证了真实 XML、MP Wrapper、子查询、UNION、默认保护、缺上下文拒绝、线程复用和异常清理。记录为 `logs/tenant-foundation-preview.log`；未对落地后的工程跑回归或执行真实 SQL。

**新增文件**均位于 `business-service/src/main/java/com/example/agent/business/tenant/`：

| 文件 | 实施内容 |
|---|---|
| `context/TenantContext.java` | 普通 `ThreadLocal<TenantScope>`。提供 `currentTenantIdOrNull()`、`requireTenantId()`、`requireTenant(expectedTenantId)`、`validateTenantId()`。缺失或租户不一致抛异常，租户 ID 限定 `[A-Za-z0-9_-]{1,64}`，适配字符串列和 SQL 字面量。 |
| `context/TenantScope.java` | `AutoCloseable` 的 `open(tenantId)` 及 `try-with-resources`。同租户可嵌套，作用域内禁止切租户，必须由创建线程按嵌套顺序关闭，关闭后恢复外层或 `ThreadLocal.remove()`。 |
| `web/LoginTenantResolver.java` | 登录前可信租户解析扩展点 `resolve(HttpServletRequest)`。 |
| `web/ConfiguredLoginTenantResolver.java` | Spring 组件，读取并校验 `app.security.tenant-id`，返回当前部署租户。 |
| `web/TenantContextFilter.java` | `OncePerRequestFilter`，仅注册在 SecurityFilterChain。安全上下文中的已认证 `AuthenticatedUser` 提供租户；未认证的 `POST /api/auth/login` 走解析器；其他匿名入口可以无作用域。包裹下游过滤器，异常也清理。认证主体类型不支持或入口残留上下文时明确失败。 |
| `async/TenantTaskDecorator.java` | Spring `TaskDecorator`。提交时捕获租户字符串，执行时建立作用域并清理。无租户任务不可继承工作线程上的其他租户；同线程嵌套恢复外层。继续用 `ChatCommand` 传用户和权限。 |
| `config/TenantMybatisConfiguration.java` | 注册 `TenantLineHandler` 和唯一 `MybatisPlusInterceptor`，加入 `TenantLineInnerInterceptor`。`getTenantId()` 用 `new StringValue(TenantContext.requireTenantId())`，默认列为 `tenant_id`。按规范化表名仅豁免全局表 `iam_permission`，新表默认过滤。 |

**现有文件改动清单**：

| 位置 | 修改 |
|---|---|
| 根 `pom.xml`、`business-service/pom.xml` | 父工程 `dependencyManagement` 追加 `com.baomidou:mybatis-plus-jsqlparser`，版本为 `${mybatis-plus.version}`；业务模块显式声明同依赖。 |
| `security/config/BusinessSecurityConfiguration.java` | `securityFilterChain` 注入 `LoginTenantResolver`，用 `addFilterAfter(new TenantContextFilter(resolver), SecurityContextHolderFilter.class)`。放在 Session 认证上下文可读且登录过滤器尚未查询账号的位置。过滤器类不额外挂 `@Component` 或单独声明 Bean，避免 Servlet 重复注册。 |
| `web/StreamMvcConfig.java` | 构造器注入 `TenantTaskDecorator`，在现有 `chatStreamExecutor()` 设置 `setTaskDecorator(...)`。保持 Bean 方法无参及现有异步配置调用。 |
| `order/adapter/persistence/mapper/OrderQueryMapper.java`、`logistics/adapter/persistence/mapper/LogisticsQueryMapper.java` | 删除当前租户的 `@Param("tenantId") String tenantId` 参数，保留归属用户参数和业务 ID。 |
| `order/application/OrderQueryService.java`、`logistics/application/LogisticsQueryService.java` | 在已有权限校验后调用 `TenantContext.requireTenant(caller.tenantId())`，防止授权快照与 SQL 作用域错配。Mapper 调用改为两个参数。 |
| `src/main/resources/mapper/order/OrderQueryMapper.xml`、`src/main/resources/mapper/logistics/LogisticsQueryMapper.xml` | 仅移除 `WHERE` 中 `o.tenant_id = #{tenantId}` 或 `s.tenant_id = #{tenantId}`，以 `WHERE o.owner_user_id = #{ownerUserId}` 起始。保留 JOIN 租户相等、业务 ID、`useCache=false` 及返回字段。 |

**落地要点**：

- 本节沿用 `APP_TENANT_ID` 及现有库表，无新增 Flyway 脚本或前端协议变更。IAM 登录查询暂时保留显式租户条件与配置租户校验，插件同时参与过滤。以后做同实例多租户登录时，要一起修改 `LoginTenantResolver` 的实现和 `DatabaseUserDetailsService`，以经过校验的登录入口租户读库。请求中的租户头或参数不能直接成为租户上下文。
- HTTP/SSE 以外的可信任务入口用 `try (TenantScope ignored = TenantScope.open(tenantId))` 包住业务调用，再进入事务或 Mapper。新线程池接装饰器；不要使用会自动继承线程状态的方式，也不要在同一事务或业务作用域内切换租户。
- 覆盖接入该配置的 MyBatis XML、注解 SQL 和 MyBatis-Plus 方法。复杂 SQL 给各表明确别名、使用标准 JOIN，并验证改写后的语义。解析失败不得回退原 SQL。直接 JDBC 等旁路需要独立租户约束，不能假设此插件覆盖。
- 用户落地后由 AI 同步 `OrderQueryServiceTest`、`LogisticsQueryServiceTest`、`BusinessDataMapperConfigurationTest`、`DatabaseAuthenticationIntegrationTest` 及受影响装配测试。补验实际拦截链、MP 与 XML 两条路径、缺失及错配租户、跨租户相同业务 ID、LEFT JOIN 未发货订单、登录与 SSE 传递清理，并保留既有接口、权限、数据归属回归。真实 MySQL 继续按用户约定手测。

### 4.2 租户写入约束和新表接入规范

- **待设计与实施**：新增租户数据由服务端作用域确定 `tenant_id`，普通更新禁止修改租户列。分别覆盖 MyBatis-Plus 实体／Wrapper、手写 SQL、批量写入和 upsert；特殊语句要明确支持范围并验证。查询插件不等于写入防护，特别是 `INSERT` 已含租户列时，默认处理会跳过租户列追加，不能依赖它校验业务传入的值。自动填充只负责默认值，写入还要有约束。
- **预计落点**：业务模块的租户 MyBatis 配置及写入约束组件、后续写入实体与 Mapper、专门的回归测试。规范化新增表的 `tenant_id NOT NULL`、租户范围内的唯一键／索引、复合外键、测试样例与共享表豁免审查。窗口中未敲定具体类名、批量实现或迁移脚本。

### 4.3 其他已记录的后续方向

- **集中会话与授权变更**：在 `business-service` 使用 Redis + Spring Session 支持共享会话与集中撤销，再设计停用账号、变更角色权限如何使旧 Session 失效和最长登录时限。Redis 存储不会自行刷新已有授权快照。依赖、配置、撤销接口和独立 Redis 验证为后续小节，尚无具体文件清单。
- **管理和运行防护**：账号、角色、授权管理接口，权限驱动的前端入口展示，登录限流、模型调用频率与并发限制、安全审计、TLS/反代部署验收。引入聊天持久化时同步实现会话／消息归属检查。部门数据范围、正在运行的 SSE 取消、甲方 SSO、员工组织同步、邮件短信适配均为后续工作。
- **模型服务远程化**：保留 `llm-api` 契约，在 `llm-client` 落地远程 `ModelClient`，按讨论计划采用 OpenFeign，补齐超时、异常映射和服务间身份校验，再由业务接入独立的 `llm-service`。动态服务发现、集中配置及可观测性按实际部署需要引入。

