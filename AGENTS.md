# spring-agent-learning 开发约束

## 项目与命令

Agent 后端支持 Tool Calling、本人订单物流、SSE、Dify Workflow。JDK 17、Maven、Spring Boot 3.5.16（MVC 6.2.19、Security 6.5.11）、MyBatis-Plus 3.5.18、MySQL 8.0+、Flyway 11.7.2。

在根目录执行。业务环境设置 `APP_TENANT_ID`、`DB_URL`、`DB_USERNAME`、`DB_PASSWORD`、`OPENAI_API_KEY`、`DIFY_API_KEY`。模型服务只配模型密钥。

```powershell
mvn clean verify
mvn test
java -jar business-service/target/business-service-0.0.1-SNAPSHOT.jar --spring.profiles.active=dev
java -jar llm-service/target/llm-service-0.0.1-SNAPSHOT.jar
```

IDEA 入口为 `BusinessServiceApplication`（8080，`dev`）和 `LlmServiceApplication`（8081）。改 POM 后重载 Maven。

## 强制规范

- 各模块用 `src/main/java/com/example/agent/`、`src/test/`，按域分 `web`、`application`、`adapter/persistence`、`tool`，命名 `*Controller`、`*Service`、`*Mapper`、`*Row`、`*Test`。工具名用 `snake_case`，权限码按业务能力命名。
- Controller 校验 DTO 并取可信授权，Service 校验权限与归属，Mapper 负责 SQL 与映射。按请求装配工具，单例禁存请求状态。
- 契约、Agent、Responses 各归其模块。业务鉴权、工具与持久化归 `business-service`。应用仅扫描本包，显式导入跨模块配置。
- 保持 `/api/chat/chat` SSE、`/api/chat/dify` JSON 和 `ProblemDetail`。SSE 用 `status/delta/done/error`，成功才发 `done`，写入失败向上传播。仅将明确的工具入参异常转成模型错误结果。SLF4J 参数化日志。
- 常规数据库操作用 MyBatis-Plus，复杂 SQL 用 Mapper XML，业务值用 `#{...}` 绑定。保留租户、归属和复合 JOIN 条件。在 `business-service/src/main/resources/db/migration/mysql/` 追加 `Vn__描述.sql`，启用 Flyway 校验，禁用 clean、自动 baseline 及 Spring SQL 初始化。仅存 BCrypt 哈希，禁止二次编码。
- 用户改主代码、POM、配置、迁移 SQL，手测 MySQL 并负责 Git 暂存、提交、推送。AI 按「定位 → 改前 → 局部改动 → 原因 → 验证」指导，审查后同步测试及回归。用 `no-db-test` 和客户端替身。

## Java 代码可读性与维护性规范（高优先级）

- 可读性与可维护性优先。按业务步骤平铺直叙，方便设置断点和单步调试，严禁炫技。
- 克制使用 Stream 和 Optional。集合转换、分组或嵌套判空超过 2 层时，一律用标准 `for` 循环和 `if-else` 展开。
- 遵循 KISS。未明确要求时，禁止主动引入策略模式、工厂模式、抽象基类或复杂泛型封装。3 个以内的分支直接写 `if-else` 或 `switch`。
- 优先用卫语句提前 `return`，减少嵌套。单个方法超过 40 行时，按业务步骤拆为命名清晰的 `private` 方法。
- 严格使用项目当前 JDK 17 的语法，禁止使用偏门语法糖。
- 在类、公共方法和关键业务逻辑处写简短中文注释，说明业务意图，避免逐行翻译代码。
- 修改已有文件时，只按本规范重构本次改动涉及的方法，禁止擅自大范围重写无关旧代码。
- 新增复杂功能或重构前，先用中文列出涉及的类、方法和实施步骤，等用户确认后再写代码。

## 红线

- AI 禁改 `src/main/**`、`pom.xml`、`application*.yml`、迁移 SQL。禁止整类替换。鉴权链、`BusinessPermissions`、`StreamMvcConfig`、模型装配和接口改动须验证调用链。
- 禁止放宽 Enforcer、依赖启动模块、向纯契约或通用 Agent 引入 Spring 和业务逻辑。禁止将 `-am` 与 `spring-boot:run` 合用。
- 禁止关闭 CSRF、取消登录后 Session ID 更新、放宽默认拒绝。禁止信任请求或模型提供的租户、用户、权限。SSE 沿用入口授权快照，保留工具复核与归属校验。
- 禁止提交或记录密码及哈希、密钥、Cookie、CSRF 令牌和 Authorization 头。禁止给 SSE 加正文缓冲或全量正文拦截器。禁止改写已执行迁移、清库、重置 `flyway_schema_history` 或放宽断言掩盖回归。

见 [项目现状](docs/PROJECT_CONTEXT.md) 与 [待实施任务](docs/PENDING_PLANS.md)。
