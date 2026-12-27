# GameEvalSys Backend 架构说明

> 基线：`vanishingblank/GameEvalSys-Backend`，分支 `master`，2026-12-23。
> 对应维护计划 G01-B（Issue #26）。本文档描述**当前源码与部署配置**；与代码冲突时以源码、测试与 [docs/security/rbac-matrix.md](./docs/security/rbac-matrix.md) 为准。
> B01 #25（构建/测试基线）、B02–B04 #27–#29（评分事务/校验/并发）、B05 #30（RBAC 与会话安全审计）、B07 #31（权威 Schema/Flyway）已于 2026-12-23 合入；下文已按最终实现更新（`clean verify` 189 tests 全绿）。

## 1. 系统上下文与部署拓扑

GameEvalSys Backend 是面向“项目评分”场景的 Spring Boot 单体应用：一个进程同时提供 REST API、SSE 监控流、Redis 缓存/会话维护与定时任务；数据持久化在 MariaDB，会话与缓存状态放在 Redis。

```text
浏览器（前端 GameEvalSys-Frontend）
        │  默认 baseURL: /api/v1  （开发环境 Vite 代理去掉 /api/v1 前缀）
        ▼
反向代理 / 网关（可选，生产由部署方提供；开发为 Vite dev server）
        │  /api/v1/**  →  http://backend:8080/**
        ▼
┌──────────────────────────── gameeval-backend (Spring Boot, :8080) ────────────────────────────┐
│  Filter chain: NotFoundFilter / TokenAuthenticationFilter / Spring Security                   │
│  Controller (@RestController) → Service 接口 → ServiceImpl → Mapper (@Select/@Insert/...)      │
│  Redis: 会话(auth:*)、业务缓存、路由缓存、在线索引；SSE 监控（/admin/monitor/stream）             │
│  Init/Scheduler: AdminInitializer、ProjectStatisticsSummaryInitializer、CacheMaintenanceScheduler │
└───────────────┬──────────────────────────────────────────────────────┬────────────────────────┘
                │ JDBC (mariadb-java-client / HikariCP)               │ RESP2 (Lettuce)
                ▼                                                      ▼
        MariaDB 11.4 (:3306)                                    Redis 7 (:6379)
        业务数据 + 统计汇总表 + 事件 update_project_status        会话/刷新令牌/黑名单/缓存/在线索引
```

外部依赖：

- **MariaDB 11.4**：唯一权威业务数据存储。应用通过 `org.mariadb.jdbc.Driver` 连接，连接池为 HikariCP。
- **Redis 7**：运行态数据。会话与令牌状态、缓存、在线用户索引都在 Redis；Redis 丢失会导致全部用户需重新登录（见 §6.4、`docs/operations/backup-restore.md`）。
- **上传服务（upload-bff）**：文件上传由外部 BFF 完成，后端通过 JWT 形式的“文件回执”（`upload.file-receipt.*`）校验文件归属与完整性，见 `SubmissionServiceImpl` / `FileReceiptVerifier`。
- **前端**：独立仓库 `AleFlyX/GameEvalSys-Frontend`，通过反向代理把 `/api/v1` 转到后端根路径（开发环境见前端 `vite.config.js` 的 rewrite）。

仓库内实际存在的部署形态：

| 形态 | 目录 | 组成 | 说明 |
|---|---|---|---|
| 单机 Docker Compose | `deploy/docker-single/` | `mariadb` + `redis` + `redis-init`（一次性）+ `backend` | 数据库首次启动自动导入 `deploy/shared/mariadb/01-schema.sql`；Redis 通过 `deploy/shared/redis/redis-init.sh` 初始化 |
| LXC 多 CT | `deploy/lxc-multi-ct/` | `CT-DB`（MariaDB，原生安装）+ `CT-REDIS`（Redis，原生安装）+ `CT-APP`（仅 `backend` 容器） | 后端只提供 `ct-backend/docker-compose.yml`；DB/Redis 使用 `ct-mariadb/01-schema.sql`、`ct-redis/redis.conf`、`ct-redis/redis-init.sh` 手工初始化 |
| 隔离测试依赖 | `deploy/test/docker-compose.yml` + `deploy/test/init-test-db.sh` | `mariadb`（127.0.0.1:13306）+ `redis`（127.0.0.1:16380） | 仅用于本地/CI 测试，禁止指向生产；由 `scripts/run-backend-tests.sh` 启动并初始化 `gameeval_test` |

配置分层（实际加载顺序）：

1. classpath `src/main/resources/application.yml`：默认值全部可用环境变量覆盖（`SPRING_DATASOURCE_*`、`SPRING_DATA_REDIS_*`、`APP_*`、`JWT_*`、`AUTH_REFRESH_COOKIE_*`、`IP2REGION_XDB_PATHS` 等），仓库内不含真实凭据。
2. 部署 profile 外部配置：`deploy/docker-single/backend/application-docker.yml` 或 `deploy/lxc-multi-ct/ct-backend/application-lxc.yml`，容器内挂载到 `/app/config/`，由 `SPRING_CONFIG_ADDITIONAL_LOCATION=/app/config/` 与 `SPRING_PROFILES_ACTIVE=docker|lxc` 加载；同名属性优先级高于 classpath。
3. `deploy/docker-single/.env` / `deploy/lxc-multi-ct/ct-backend/.env`：Compose 变量，注入容器环境变量；模板见各自 `.env.example`，**不得提交真实值**。
4. `deploy/test` 与 `.github/workflows/ci.yml`：测试通过环境变量指向隔离库/Redis（`SPRING_DATA_REDIS_DATABASE=1`、`APP_ADMIN_INIT_ENABLED=false`、`APP_CACHE_SCHEDULER_ENABLED=false`）。

> 注意：
> - `application.yml`（及 `application.template.yml`）已显式声明 `app.security.trusted-proxies: ${APP_SECURITY_TRUSTED_PROXIES:127.0.0.0/8,::1/128,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16}`（默认回环+私网，B05）；两个 compose 与 `.env.example` 均已透传 `APP_SECURITY_TRUSTED_PROXIES`。仅当直连对端属于可信代理时才读取 `X-Forwarded-For`/`X-Real-IP`（`ClientIpResolver`）；若后端可能被不可信内网客户端直达，应把该值收窄为仅反代地址。
> - `app.cors.allowed-origins` 未在 `application.yml` 声明，`CorsConfig` 通过 `CorsConfig` 内置默认值或 env `APP_CORS_ALLOWED_ORIGINS` 宽松绑定读取；两个 compose 已透传 `APP_CORS_ALLOWED_ORIGINS`。生产务必显式设置允许来源，禁止 `*`（`*` 会退化为反射任意来源 + 凭据，见 `docs/security/rbac-matrix.md` §6.2）。

## 2. 代码模块与职责

基础包：`com.eval.gameeval`（`src/main/java/com/eval/gameeval/`）。启动类 `GameEvalApplication` 标注 `@SpringBootApplication`、`@EnableCaching`、`@EnableAsync`、`@EnableScheduling`。

| 目录 / 包 | 职责 | 关键类（数量为当前实测） |
|---|---|---|
| `controller/` | REST 入口：参数绑定与 `@Valid` 校验、取当前用户 ID、调用 Service 接口、返回 `ResponseVO` / `ResponseEntity`；部分方法带 `@LogRecord`（登录/刷新/登出已移除，避免敏感入参/返回值入日志） | 14 个：`AuthController`、`UserController`、`ProjectController`、`GroupController`、`ReviewerGroupController`、`ScoringStandardController`、`ScoringRecordController`、`ScoringOverviewController`、`ProjectStatisticsController`、`PlatformStatisticsController`、`SubmissionController`、`AdminSessionController`、`MenuController`、`SystemMonitorController` |
| `service/` + `service/impl/` | 业务规则、权限/归属校验、事务边界、缓存读写与失效、异步任务编排 | 11 个接口与 13 个实现（见 §2.2） |
| `mapper/` | MyBatis / MyBatis-Plus 数据访问；全部为注解 SQL（`@Select`/`@Insert`/`@Update`/`@Delete`）或 `BaseMapper`，**无 Mapper XML** | 15 个：`UserMapper`、`ScoringStandardMapper`、`ScoringIndicatorMapper`、`ScoringIndicatorCategoryMapper`、`ProjectMapper`、`ProjectGroupMapper`、`ProjectGroupInfoMapper`、`ProjectScorerMapper`、`ScoringRecordMapper`、`ScoringRecordDetailMapper`、`ProjectStatisticsSummaryMapper`、`ReviewerGroupMapper`、`ReviewerGroupMemberMapper`、`MenuMapper`、`SubmissionRecordMapper` |
| `models/` | `DTO/` 请求模型（按领域分组，带 Jakarta Validation 注解）、`VO/` 响应模型（含统一 `ResponseVO<T>`）、`entity/` 数据库实体（19 个）、`enums/` 角色/项目状态枚举 | 例如 `models/VO/ResponseVO.java`、`models/entity/User.java`、`models/enums/enums.java`（`UserRole`、`ProjectStatus`） |
| `security/` | JWT 签发与解析、Redis 会话存储、当前用户上下文、客户端 IP 代理信任边界、上传回执校验 | `JwtTokenService`、`AuthSessionStore`、`CurrentUserContext`、`ClientIpResolver`、`FileReceiptVerifier`、`FileReceiptClaims` |
| `interceptor/` | Servlet 过滤器与 Spring Security 异常响应、未知路由 404 统一响应 | `TokenAuthenticationFilter`、`NotFoundFilter`、`NotFoundExceptionAdvice`、`RestAuthenticationEntryPoint`、`RestAccessDeniedHandler` |
| `config/` | 安全过滤链（含 CORS 预检）、CORS、Redis 序列化 | `SecurityConfig`、`CorsConfig`、`RedisConfig` |
| `exception/` | 业务异常与全局异常处理 | `GlobalExceptionHandler`、`BusinessException`（400/401/403/404/409/500 + 可选 `retryable`）、`ScoringConflictException`（409 + `retryable=true`） |
| `aspect/` | 操作日志切面与敏感信息脱敏 | `@LogRecord`、`LogAspect`、`SensitiveDataMasker`（参数/返回值/`ResponseEntity` 头脱敏） |
| `logging/` | 内存环形缓冲：捕获 WARN 及以上日志（最多 5 条），供监控接口读取 | `RecentWarnErrorLogAppender`、`RecentWarnErrorLogStore` |
| `init/` | 启动初始化、汇总表回填、缓存预热与状态纠偏定时任务 | `AdminInitializer`、`ProjectStatisticsSummaryInitializer`、`CacheMaintenanceScheduler`、`OverviewWarmupService` |
| `util/` | Redis 键与基础操作、缓存工具、Token 工具、IP 归属地 | `RedisKeyUtil`、`RedisBaseUtil`、`RedisToken`、`TokenUtil`、`IpLocationService`、`MenuRouteCacheUtil`、`OverviewCacheUtil`、`ProjectCacheUtil`、`ScoringOverviewCacheUtil`、`ScoringRecordCacheUtil`、`StandardCacheUtil` |

### 2.1 Web 层接口分组

| 领域 | Controller | 主要路径（前缀） |
|---|---|---|
| 认证与会话 | `AuthController` | `/auth`：`POST /login`、`POST /refresh`、`POST /logout`、`GET /me`、`GET /routes`、`GET /sessions/me` |
| 用户 | `UserController` | `/users`：创建/更新/批量状态/修改密码/删除/列表/概览/批量查询 |
| 项目 | `ProjectController` | `/projects`：创建、更新、`POST /{id}/end`、列表、概览、详情、`GET /authorized`、`/{id}/groups`、`/{id}/records` |
| 项目统计与导出 | `ProjectStatisticsController` | `/projects/{id}/statistics`、`/statistics/groups/{groupId}`、`/export`、`/export/group-indicator-items`、`/export/abnormal-scores` |
| 平台统计 | `PlatformStatisticsController` | `GET /statistics/platform` |
| 小组 | `GroupController` | `/groups`：创建、批量创建、加入项目、更新、列表、概览 |
| 评审组 | `ReviewerGroupController` | `/reviewer-groups`：创建、列表、详情、更新、概览 |
| 打分标准 | `ScoringStandardController` | `/scoring-standards`：创建、列表、详情、概览、更新 |
| 打分记录 | `ScoringRecordController` | `/scoring/records`：`POST` 提交/修改打分、`GET` 查询；`ScoringOverviewController`：`GET /scoring/overview` |
| 作业提交 | `SubmissionController` | `/submissions`：`/my/projects`、`/my`、`POST` 创建/覆盖提交、`/my/history`、`/my/score`、`POST /callback`（BFF 上传回调） |
| 作业评分 | `SubmissionGradingController` | `/submissions/grading-list`、`/grading-stats`、`/{id}`、`/{id}/ai-score`、`POST /{id}/score`、`PUT /{id}/score/finalize`、`POST /{id}/return` |
| 管理端会话 | `AdminSessionController` | `/admin`：`/sessions`、`/online-users`、`/online-users/overview`、`POST /sessions/{sid}/kick`、`POST /users/{userId}/kick-all` |
| 菜单管理 | `MenuController` | `/admin/menus`：列表、详情、SQL、创建、更新、删除 |
| 服务监控 | `SystemMonitorController` | `/admin/monitor`：`/stream`（SSE）、`/dashboard`、`/overview`、`/health`、`/datasource`、`/redis`、`/jvm`、`/os`、`/config`、`/logs` |

### 2.2 业务层实现

| 实现类 | 主要职责 |
|---|---|
| `AuthServiceImpl` | 登录（BCrypt 校验、签发 Access Token、生成 sid/jti/refresh、写 Redis 会话、写 Refresh Cookie；登录元数据经 `ClientIpResolver` 解析 IP）、刷新令牌（校验 DB 用户启用/删除、DB 角色、会话 tokenVersion，轮换 refresh 并拉黑旧 access `jti`；重放撤销会话）、登出、当前用户 Profile 与权限（`AuthProfileVO.permissions` 形如 `menu:<menuCode>:view`）、路由树（按角色缓存）、会话与在线用户查询/踢下线（`admin` 不可踢 `super_admin`）、在线用户概览预热 |
| `UserServiceImpl` | 用户 CRUD、批量启停/删除、修改密码；`admin` 不可创建/修改/设为/删除 `super_admin`、不可删除其他 admin；删除/禁用/改密/角色变更等路径调用 `AuthSessionStore.bumpTokenVersion` + `clearUserSessions` 撤销会话 |
| `ProjectServiceImpl` | 项目创建/更新/结束、列表/详情/授权项目/概览、项目-小组与评分用户关联校验、缓存失效、状态纠偏、缓存预热；`getProjectDetail` 归属校验（管理员或已分配 `project_scorer`）；项目配置变化后通过 `afterCommit` 触发恶意标记重算；`endProject`/`reconcileProjectStatuses` 存在已知 `end_date` 冲突（见 §5.4） |
| `GroupServiceImpl`、`ReviewerGroupServiceImpl` | 小组/评审组 CRUD、成员与项目关联、归属与引用校验、概览缓存 |
| `ScoringStandardServiceImpl` | 打分标准与指标/分类的 CRUD、列表/详情/概览缓存、空值缓存与预热 |
| `ScoringRecordServiceImpl` | 评分提交/修改（B02–B04）：全部指标完整性/归属/重复/范围/精度校验（`REQUIRE_ALL_STANDARD_INDICATORS=true`、`SCORE_MAX_SCALE=2`）、服务端 `BigDecimal` 汇总 `total_score`、恶意标记阈值/算法计算；`project_group` 行锁 + 锁定读 + `DuplicateKeyException` 回退更新；业务校验失败抛 `BusinessException`、并发冲突抛 `ScoringConflictException`（409 + `retryable`）；`afterCommit` 清理缓存并触发统计汇总/恶意标记异步重算（见 §4.3、§7） |
| `ProjectStatisticsServiceImpl` | 项目/平台统计查询、异常分数、Excel 导出（Apache POI）、统计缓存与平台统计预热；读取汇总表并做归一化/异常处理 |
| `ProjectStatisticsSummaryRebuildService` | 异步/事务化的统计汇总重建：删除并重写项目、小组、指标、评委分布四张汇总表 |
| `ProjectMaliciousRebuildTaskService` | `@Async` 项目恶意标记重算：阈值模式或 MAD 离群算法（`AUTO`），最多重试 2 次；任务状态写入 Redis |
| `SubmissionServiceImpl` | 学生提交列表/详情/历史/成绩查询、创建/覆盖提交（校验项目提交开关、时间窗、回执）、BFF 上传回调（仅处理当前登录用户）；提交提交后按项目 AI 开关登记后台评分任务 |
| `SubmissionGradingServiceImpl` | 教师/评分员按项目归属查询作业、AI 参考分与统计；保存草稿、确认最终成绩、打回；AI 参考分必须有匹配当前提交版本的 `READY` 任务 |
| `service/submission/*` | AI 作业评分后台链路：`SubmissionGradeJobs` 幂等登记与队列控制、`SubmissionGradeLeases` 租约/栅栏/发布、`SubmissionGradeWorker` 工作线程、`SubmissionContentExtractor` 文件文本提取、`SubmissionRubricLoader` 标准读取、`SubmissionGradeMeter` 独立额度 |
| `AiSubmissionGrader` | 组装 DeepSeek 请求、校验逐指标结构/范围/精度、服务端汇总总分，非法输出最多修复一次 |
| `MenuServiceImpl` | 菜单树/SQL 查询与菜单 CRUD；菜单变化后递增路由缓存版本号 |
| `SystemMonitorServiceImpl` | 采集 JVM/OS/数据源/Redis/配置/最近告警日志；SSE 监控流（`ScheduledExecutorService`，非 `@Async`） |

### 2.3 横切组件职责

- **`SecurityConfig`**：无状态安全过滤链；启用 `.cors(withDefaults())`（复用 `CorsConfig`，预检在鉴权前处理）；按路径授权（见 §5.1）并把 `TokenAuthenticationFilter` 与 `NotFoundFilter` 插到 `UsernamePasswordAuthenticationFilter` 之前；禁用 CSRF、formLogin、httpBasic；注册 401/403 处理器；提供 `BCryptPasswordEncoder`。
- **`TokenAuthenticationFilter`**：从 `Authorization: Bearer <token>` 解析 Access Token；仅对精确路径 `/admin/monitor/stream` 额外允许 `accessToken` 查询参数（带 Authorization 头优先）；`RedisToken` 校验通过后**每请求再查 DB `sys_user`**：不存在/停用/删除不建立认证，以 DB `role` 作为 authority（`ROLE_<role>`），principal 为 `userId`；校验/DB 异常不抛异常，清空上下文后继续链，由后续授权与入口处理器返回 401。
- **`RedisToken`**：Access Token 的运行时校验器。校验 JWT 签名/签发者/`type=access`，再查 Redis：`jti` 是否黑名单、`sid` 对应会话是否存在且 `userId` 与 `sub` 一致、Token 内 `tokenVersion` 与 Redis 当前版本一致；通过后刷新 `lastActiveAt` 与在线索引。refresh 成功后旧 access `jti` 也会写入黑名单。
- **`CurrentUserContext`**：从 `SecurityContextHolder` 取 principal（`Long` 用户 ID），供 Controller 注入当前用户。
- **`RedisConfig`**：`RedisTemplate<String,Object>` 使用 String key + Jackson JSON value；启用受限的多态类型校验（仅允许 `com.eval.gameeval`、`java.lang`、`java.math`、`java.time`、`java.util`）。
- **`NotFoundFilter`、`NotFoundExceptionAdvice`、`RestAuthenticationEntryPoint`**：统一 404/401 JSON 响应。`RestAuthenticationEntryPoint` 判断路径存在性：未认证且未匹配路由返回 404；未认证访问 `/actuator/**` 视为受保护路由返回 401；已认证未知路由由 `NotFoundExceptionAdvice`（`NoResourceFoundException`）返回 `ResponseVO` 404，并写 `X-Error-Written` 避免 `NotFoundFilter` 重复写；`RestAccessDeniedHandler` 返回 403。
- **`GlobalExceptionHandler`**：处理 `BusinessException`（HTTP 200 + 业务码 400/401/403/404/409/500 + 可选 `retryable`）、参数校验/绑定/类型不匹配/缺少参数或请求头/JSON 解析错误（HTTP 400 + `ResponseVO`，`data` 为 `ErrorDetailVO{code, errors[]}`）、并发冲突（`ConcurrencyFailureException`/`QueryTimeoutException`/`DuplicateKeyException` → HTTP 200 + `code=409` + `retryable=true`）、`DataIntegrityViolationException`/其他 `DataAccessException`/未预期 `RuntimeException`（HTTP 500 + `code=500` + `retryable=false`）。
- **`LogAspect` + `@LogRecord` + `SensitiveDataMasker`**：对标注方法做环绕日志（参数、耗时、返回值/异常）；参数与返回值统一经 `SensitiveDataMasker` 脱敏（password/token/authorization/cookie/Set-Cookie/secret 等，含嵌套对象/集合/`ResponseEntity` 头与字符串回退）；不写入数据库。`AuthController` 的登录/刷新/登出不使用 `@LogRecord`。`RecentWarnErrorLogStore` 仅保存最近 5 条 WARN+ 日志在 JVM 内存中。
- **`ClientIpResolver`**：代理信任边界解析（`app.security.trusted-proxies`，默认回环+私网）；仅可信 `remoteAddr` 才读 `X-Forwarded-For`（从右向左跳过可信代理）/`X-Real-IP`，否则直接用 `remoteAddr`；登录元数据（IP/归属地/设备）使用其结果。
- **`IP 归属地`**：`IpLocationService` 加载 `ip2region.xdb`（v4）与 `ip2region_v6.xdb`（v6），默认 `classpath:/ip2region/...`，可用 `IP2REGION_XDB_PATHS` 覆盖；登录时记录 `loginLocation`。

## 3. 依赖关系

### 3.1 外部依赖（`pom.xml` 实测）

| 依赖 | 版本 / 说明 |
|---|---|
| Java / Spring Boot | Java 17；`spring-boot-starter-parent` 3.2.12（G04-B 批 1a；3.2 线最后补丁，仍 EOL） |
| Web / Security / Validation / AOP / Actuator | `spring-boot-starter-web`、`spring-boot-starter-security`、`spring-boot-starter-validation`、`spring-boot-starter-aop`、`spring-boot-starter-actuator` |
| Redis | `spring-boot-starter-data-redis`（Lettuce；`application*.yml` 指定 `protocol-version: RESP2`） |
| 持久层 | `mybatis-spring-boot-starter` 3.0.3、`mybatis-plus-boot-starter` 3.5.5、`mariadb-java-client`、`mysql-connector-j`（runtime；迁移脚本为 MariaDB 语法，未验证 MySQL 8） |
| 数据库迁移 | Flyway 11.8.2（`flyway-core` + `flyway-mysql`，覆盖 Spring Boot 管理的 9.22.3 以支持 MariaDB 11.4）；`spring.flyway.*` 见 `application.yml` |
| JWT | `jjwt-api` / `jjwt-impl` / `jjwt-jackson` 0.11.5（HMAC-SHA256，密钥来自 `jwt.secret`） |
| 工具 | Hutool 5.8.22、Apache POI 4.1.2（Excel 导出）、ip2region 3.3.7、Lombok 1.18.36、Jackson 2.18.13（`jsr310`；覆盖 Boot 托管的 2.15.4） |
| 运行时覆盖（G04-B 批 1a） | Tomcat 10.1.63、MariaDB Connector/J 3.3.7、Netty 4.1.137.Final；其余版本随 Boot 3.2.12 BOM。审计、P0 与后续桥接（Boot 3.5.16）/目标（Boot 4.2.1）批次见 [docs/dependencies/dependency-audit-2026-12-23.md](./docs/dependencies/dependency-audit-2026-12-23.md) |
| OpenAPI（F07-B #33） | `springdoc-openapi-starter-webmvc-ui` 2.5.0（`springdoc.version`；swagger-core-jakarta 2.2.21、swagger-ui 5.13.0）；`commons-lang3.version=3.18.0` 覆盖 GHSA-j288-q9x7-2f5v。`OpenApiConfig` 定义 info/全局 `bearerAuth` 并移除环境 servers；契约快照 `docs/api/openapi.json`；`SecurityConfig` 仅 `ROLE_super_admin`；`OPENAPI_ENABLED`（默认 true）控制生成/UI；`OpenApiContractTest` 在 `clean verify` 校验 |
| 测试 / 质量 | `spring-boot-starter-test`、JaCoCo 0.8.11（`verify` 阶段 `LINE COVEREDRATIO` 门禁 **30%（0.30）**；2026-12-23 最终 `clean verify`（280 tests）实测行覆盖 66.0%（4,830/7,316）、指令覆盖 68.5%（21,646/31,623）；B01 基线行覆盖约 13% 时曾临时降至 10%，B02–B05 后恢复 30%；Lombok 1.18.36 生成方法带 `@lombok.Generated` 被 JaCoCo 过滤，统计口径为手写代码；以 `pom.xml` 与 JaCoCo 报告为准） |

> Actuator 依赖存在，但仓库未配置 `management.*` 自定义暴露（默认仅 `health` 等少量端点；非 `health` 端点暴露情况未验证，生产如需暴露须同时评估安全规则）；`/actuator/**` 在 `SecurityConfig` 中要求 `ROLE_super_admin`，未认证访问返回 401（不是 404），`/actuator/health` 返回原生 `{"status":"UP"}` 而非 `ResponseVO`。日常可观测性主要由 `/admin/monitor/**` 提供。

### 3.2 分层调用规则

```text
controller ──► service 接口 ──► service.impl ──► mapper / BaseMapper ──► MariaDB
                                      │
                                      ├──► util/*CacheUtil ──► RedisBaseUtil ──► RedisTemplate
                                      ├──► AuthSessionStore / RedisToken / JwtTokenService ──► Redis
                                      ├──► 其他 Service（异步重算等）
                                      └──► TransactionSynchronizationManager（afterCommit）
```

约定：

- Controller 只依赖 Service 接口与 `CurrentUserContext`，不直接调用 Mapper、不写业务规则。
- Service 实现之间允许有限协作（如 `ScoringRecordServiceImpl` 触发 `ProjectMaliciousRebuildTaskService`、`ProjectStatisticsSummaryRebuildService`；`AuthServiceImpl` 使用 `RedisToken`、`AuthSessionStore`），但避免循环依赖。
- Mapper 只做数据访问；动态 SQL 使用 `@Select("<script>...")` 注解，不新增 XML。
- 跨表写操作由 Service 负责事务与顺序，数据库外键/唯一键作为最终一致性兜底。

### 3.3 关键组件依赖（源码字段实测）

| 组件 | 直接依赖（关键项） | 说明 |
|---|---|---|
| `AuthServiceImpl` | `UserMapper`、`MenuMapper`、`RedisToken`、`TokenUtil`、`JwtTokenService`、`AuthSessionStore`、`MenuRouteCacheUtil`、`RedisBaseUtil`、`PasswordEncoder`、`IpLocationService`、`OverviewCacheUtil` | 登录/刷新（DB 校验、轮换+拉黑旧 access）/登出/Profile/路由/会话管理；`AuthController` 另注入 `ClientIpResolver` 解析登录 IP |
| `RedisToken` | `JwtTokenService`、`AuthSessionStore` | 校验 Access Token 与 Redis 会话/版本/黑名单 |
| `UserServiceImpl` | `UserMapper`、`ReviewerGroupMapper`、`ReviewerGroupMemberMapper`、`AuthSessionStore`、`PasswordEncoder`、`OverviewCacheUtil` | 用户写路径撤销会话 |
| `ProjectServiceImpl` | `ProjectMapper`、`ProjectGroupMapper`、`ProjectGroupInfoMapper`、`ProjectScorerMapper`、`ScoringStandardMapper`、`ScoringRecordMapper`、`UserMapper`、`ReviewerGroupMemberMapper`、`ReviewerGroupMapper`、`ProjectCacheUtil`、`ProjectMaliciousRebuildTaskService` | 项目 CRUD、授权关系、缓存、afterCommit 重算 |
| `ScoringRecordServiceImpl` | `ScoringRecordMapper`、`ScoringRecordDetailMapper`、`ProjectMapper`、`ProjectGroupMapper`、`ProjectGroupInfoMapper`、`ProjectScorerMapper`、`ScoringIndicatorMapper`、`UserMapper`、`ScoringRecordCacheUtil`、`ScoringOverviewCacheUtil`、`ProjectCacheUtil`、`ProjectStatisticsSummaryRebuildService`、`ProjectMaliciousRebuildTaskService` | 评分写入（行锁/锁定读/DuplicateKey 回退/异常契约）与 `afterCommit` 缓存失效、异步重算触发 |
| `ProjectStatisticsSummaryRebuildService` | `ProjectMapper`、`ScoringRecordMapper`、`ProjectStatisticsSummaryMapper`、`ProjectCacheUtil` | 四张汇总表重建 |
| `ProjectMaliciousRebuildTaskService` | `ScoringRecordMapper`、`ProjectCacheUtil`、`ProjectStatisticsSummaryRebuildService` | 恶意标记重算与任务状态缓存 |
| `SubmissionServiceImpl` | `ProjectMapper`、`SubmissionRecordMapper`、`UserMapper`、`FileReceiptVerifier` | 提交与上传回执校验 |
| `MenuServiceImpl` | `UserMapper`、`MenuMapper`、`MenuRouteCacheUtil` | 菜单 CRUD、路由缓存版本 |
| `SystemMonitorServiceImpl` | 环境/数据源/Redis/日志存储等（`SystemMonitorController` 调用） | 监控指标与 SSE |
| `CacheMaintenanceScheduler` | `ProjectServiceImpl`、`ScoringStandardServiceImpl`、`ProjectStatisticsServiceImpl`、`OverviewWarmupService` | 定时纠偏与缓存预热 |
| `OverviewWarmupService` | `ProjectServiceImpl`、`ScoringStandardServiceImpl`、`UserServiceImpl`、`GroupServiceImpl`、`ReviewerGroupServiceImpl`、`AuthServiceImpl` | 概览缓存预热 |
| `ProjectStatisticsSummaryInitializer` | `ProjectMapper`、`ProjectStatisticsSummaryMapper`、`ProjectStatisticsSummaryRebuildService` | 首次启动且汇总表为空时回填 |

缓存工具依赖链：`*CacheUtil` → `RedisBaseUtil` → `RedisTemplate<String,Object>` ↔ Redis；`AuthSessionStore` 直接使用 `RedisTemplate`；`MenuRouteCacheUtil` → `RedisBaseUtil`（路由键与版本号）。

## 4. 请求处理流

### 4.1 通用链路

> **请求 ID（G06-B #35）**：`RequestIdFilter`（`Ordered.HIGHEST_PRECEDENCE`，先于 Spring Security）解析请求头 `X-Request-Id`（合法 `^[A-Za-z0-9._-]{8,64}$` 沿用，否则生成 UUID），写入 MDC `requestId`、请求属性与响应头，`finally` 中仅移除自身 MDC key。所有响应（含 400/401/403/404/500、业务错误、CORS 预检/拒绝）均带 `X-Request-Id`，响应体 `ResponseVO` 结构不变；CORS `Access-Control-Expose-Headers` 暴露该头；`logback-spring.xml` pattern 含 `[%X{requestId:-}]`。详见 [docs/operations/observability.md](./docs/operations/observability.md)。

1. Servlet 容器（默认 8080）接收请求。
2. Spring Security 过滤链：`NotFoundFilter`、`TokenAuthenticationFilter` 位于 `UsernamePasswordAuthenticationFilter` 之前；`TokenAuthenticationFilter` 尝试认证（JWT + Redis 会话 + 每请求 DB 用户状态/角色），失败时清空上下文并继续链。CORS 预检由 Spring Security `.cors(withDefaults())` 在鉴权前处理：允许来源 200、不允许来源 403。
3. 授权规则见 §5.1；未认证由 `RestAuthenticationEntryPoint` 输出 JSON 401（路径不存在且未认证返回 404；未认证访问 `/actuator/**` 按受保护路由返回 401）；无权限由 `RestAccessDeniedHandler` 输出 JSON 403。
4. `DispatcherServlet` 路由到 `@RestController`；`@Valid` 校验失败由 `GlobalExceptionHandler` 输出 400 + `ErrorDetailVO`。
5. Controller 用 `CurrentUserContext.getCurrentUserId()` 取用户 ID，调用 Service 接口；Service 完成归属/状态校验、事务、缓存与异步触发，返回 `ResponseVO<T>`；业务校验失败可抛 `BusinessException`（由 `GlobalExceptionHandler` 转 HTTP 200 + 业务 `code`，异常传播触发事务回滚）。
6. 响应序列化为 JSON；已认证访问未知路由由 `NotFoundExceptionAdvice` 捕获 `NoResourceFoundException` 返回统一 404 `ResponseVO`（`X-Error-Written` 防重复）；`NotFoundFilter` 在响应 404 且未被写时补写统一 JSON。

**响应契约要点（前端/调用方必须同时判断 HTTP 状态与业务 code）**：

- 正常业务响应：HTTP 200，body 为 `{code, message, data}`；普通业务错误（Service 返回 `ResponseVO.badRequest/unauthorized/forbidden/notFound/error` 或抛 `BusinessException`）为 **HTTP 200 + body `code=400/401/403/404/500`**。
- 评分并发冲突（B04）：HTTP 200 + `{"code":409,"message":...,"data":null,"retryable":true}`（`ScoringConflictException` 或 `GlobalExceptionHandler` 捕获 `ConcurrencyFailureException`/`QueryTimeoutException`/`DuplicateKeyException`）；评分提交是幂等 upsert，可安全重试同一请求。未预期异常/非唯一约束的数据访问错误为 HTTP 500 + `{"code":500,...,"retryable":false}`。
- 参数校验错误：HTTP 400，`{code: 400, message, data: {code: "VALIDATION_ERROR", errors: [{field, message}]}}`（绑定/类型/缺参/缺请求头/JSON 解析等有对应 `ErrorDetailVO.code`）。
- 安全层：未认证 401、无权限 403、未知路由 404（未认证未知路由由入口处理器返回 404；已认证未知路由由 `NotFoundExceptionAdvice` 返回 `ResponseVO` 404）；body 为 `{code, message, data: null}`（`message` 分别为“未登录或登录已过期”“权限不足，禁止访问”“资源不存在”）。未认证访问 `/actuator/**` 返回 401；`/actuator/health` 成功响应为 Actuator 原生 `{"status":"UP"}`。
- 登录失败（密码错/用户不存在/禁用）统一 HTTP 200 + `code=401`、`用户名或密码错误`、不写 Cookie；刷新失败 HTTP 200 + `code=401` 且清除 Refresh Cookie。
- 因此前端既不能只看 HTTP 200，也不能只看 `code`；现有前端 `request.js` 同时处理两者，并对 `code=409`/`retryable=true` 可做幂等重试。完整状态码表见 `docs/security/rbac-matrix.md` §2.2。

### 4.2 登录、刷新与会话

```text
POST /auth/login {username,password}（无 @LogRecord，避免密码/令牌入日志）
  AuthController.login
    → buildLoginMeta: ClientIpResolver.resolve(request)（仅可信代理读 X-Forwarded-For/X-Real-IP，否则 remoteAddr）
        + User-Agent 设备解析 + ip2region 归属地
    → AuthServiceImpl.login
        UserMapper.selectByUsername → PasswordEncoder.matches(BCrypt)；失败统一 401 "用户名或密码错误"、不写 Cookie
        TokenUtil 生成 sid、jti、refreshToken、refreshTokenId
        JwtTokenService 生成 Access Token（claims: username/role/sid/type=access/tokenVersion；sub=userId；jti；iss）
        AuthSessionStore.saveSession(sid, userId, username, role, ip, device, loginLocation)
        AuthSessionStore.updateAccessInfo(sid, jti, accessExp)
        AuthSessionStore.addUserSession(userId, sid) + saveRefresh(sid, SHA-256(refreshToken), tokenId)
        AuthSessionStore.enforceSessionLimit(userId)（按 loginAt 淘汰最旧会话，默认最多 10 个）
        AuthSessionStore.touchUserOnlineIndex(userId)
    → 响应体 {token, sid, expireTime, userInfo}（refreshToken 标注 @JsonIgnore，不入响应体）；
       同时 Set-Cookie: refreshToken（HttpOnly/Secure/SameSite=None/Path=/api/v1/auth/refresh/Max-Age=604800，由 auth.refresh-cookie.* 控制）
POST /auth/refresh {sid} + Cookie refreshToken（无 @LogRecord；失败清除 Cookie）
  → AuthServiceImpl.refresh：
      参数缺失 → 400
      校验 sid 与 Cookie 中 refreshToken 的 SHA-256 是否匹配 Redis auth:refresh:{sid}.tokenHash
        不匹配（旧 token 重放/错误 Cookie）→ 撤销该 sid 会话并清理 refresh/在线索引，返回 401
      读取会话并校验 DB sys_user 存在、未删除、已启用；角色以 DB role 为准；不满足 → 清理会话返回 401
      校验会话保存的 tokenVersion == Redis 当前 tokenVersion；不一致（改密/角色变更/强制下线）→ 清理会话返回 401
      生成新 Access Token（DB role、当前 tokenVersion、新 jti）；将旧 access jti 写入黑名单（TTL=旧 token 剩余有效期）；
      覆盖保存新 refresh 摘要（严格单次轮换，旧 refresh 立即失效）；刷新会话/用户会话 TTL 与在线索引
    → 响应体 {token, sid, expireTime}（refreshToken 仍仅通过新 Set-Cookie 下发）
POST /auth/logout + Authorization: Bearer <token>（无 @LogRecord）
  → AuthController 从 header 提取 token → AuthServiceImpl.logout → RedisToken.deleteToken
      删除 auth:session:{sid}、auth:refresh:{sid}、从 auth:user:sessions:{userId} 移除 sid、重建在线索引
      将当前 jti 写入 auth:blacklist:access:{jti}（TTL 为 Access Token 剩余有效期）
      返回 200 并清除 Refresh Cookie
GET /auth/me    → AuthProfileVO{id, username, name, role, roles, permissions}（权限=可访问菜单的 menu:<code>:view）
GET /auth/routes → 按当前用户角色与菜单版本返回路由树（MenuMapper 查询 + MenuRouteCacheUtil 缓存）
GET /auth/sessions/me → 当前用户的会话列表（含在线判定/最近活跃/登录地点等）
```

- 每请求认证见 §5.2：`TokenAuthenticationFilter` 在 `RedisToken` 校验通过后再查 DB `sys_user`；DB 停用/删除/改角色立即生效。
- 登录/刷新失败不区分账号不存在/密码错误/令牌哪一步失败；日志与响应不含密码、refresh/access token、Cookie、密钥（见 §4.6）。
- 严格单次 refresh：并发/多标签同时用同一旧 refresh 刷新时，先成功者覆盖摘要，后到者因不匹配触发会话撤销（多标签需前端 `refreshPromise` 串行化；见 `docs/security/rbac-matrix.md` §10.1）。

### 4.3 评分提交流程（B02–B04 已落地）

`POST /scoring/records` → `ScoringRecordController.submitScore` → `ScoringRecordServiceImpl.submitScore`（`@Transactional(rollbackFor = Exception.class)`）：

1. **只读前置校验（任何写库之前）**：登录用户存在；请求非空；项目存在且 `status=ongoing` 且当前时间在 `[startDate, endDate]`；小组存在且属于项目；当前用户为项目 `project_scorer`；提交的 `scores` 非空、指标 ID 非空且不重复；每个指标必须属于项目关联 `scoring_standard`（`REQUIRE_ALL_STANDARD_INDICATORS=true` 时要求覆盖全部指标，缺项报错）；分数在指标 `[min_score, max_score]` 内；精度 `SCORE_MAX_SCALE=2`（`stripTrailingZeros()` 后小数位 >2 拒绝，如 `1.230` 允许、`1.234` 拒绝）；总分/明细由服务端统一 `BigDecimal` 计算（`RoundingMode.UNNECESSARY`，总分上限 `SCORE_DECIMAL_LIMIT=99999999.99`）。校验失败抛 `BusinessException.badRequest/forbidden/unauthorized`（异常传播触发回滚，HTTP 200 + 业务码，零数据库变更）。
2. **加锁与写入（同一事务）**：先 `ScoringRecordMapper.lockProjectGroupForUpdate(projectId, groupId)` 锁定 `project_group` 行（串行化同一项目-小组写入，避免唯一索引 gap lock 互等）；再 `selectByUniqueKeyForUpdate(projectId, groupId, userId)` 锁定读最新主记录：存在则更新主记录 + 删除旧明细 + 批量插入新明细；不存在则插入主记录，若命中 `uk_project_group_user` 的 `DuplicateKeyException`，读取最新记录并自动转为更新（`selectByUniqueKeyForUpdate` 仍查不到则抛 `ScoringConflictException`）。主记录与明细写入在同一事务，异常向上抛出（不再吞异常），失败整体回滚。
3. **恶意标记**：按项目 `malicious_rule_type` 计算 `is_malicious`（`THRESHOLD` 直接按阈值；`AUTO` 在事务内以同项目同组最新评分（`selectGroupScoresForUpdate` 锁定读）用 MAD 离群算法判定并更新当前记录）。
4. **afterCommit 副作用**：事务成功提交后执行缓存失效（`scoringRecordCacheUtil.clearUserProjectRecordsCache`、`scoringOverviewCacheUtil.clearUserOverviewCache`、`projectCacheUtil.clearProjectStatisticsCache`），并触发 `ProjectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummaryAsync(projectId)` 与（`AUTO` 规则时）`ProjectMaliciousRebuildTaskService.rebuildProjectMaliciousFlagsAsync(...)`；各项在 `runAfterCommitSafely` 中相互隔离，提交后失败仅记日志，不影响已提交评分；事务回滚/提交失败不执行。
5. **响应**：成功返回 `ScoringRecordVO`（`ResponseVO.success`）；参数/业务校验失败 HTTP 200 + `code=400/401/403/404`（`BusinessException`）；并发冲突/行锁或唯一冲突重试失败 HTTP 200 + `code=409` + `retryable=true`（`ScoringConflictException` / `GlobalExceptionHandler`）；未预期/数据访问异常 HTTP 500 + `code=500` + `retryable=false`。

**并发契约（B04）**：同一 `(project_id, group_info_id, user_id)` 的并发首次提交由 `project_group` 行锁串行化；后到事务等待行锁后可读到先到事务已提交记录并转为修改；不同小组/不同项目的评分写入在 `project_group` 行锁层面互不阻塞（InnoDB 外键校验仍会对父项目行取共享锁；与摘要重建项目行排他锁的互等/既有锁序反转见 §7.1）；不同用户各自唯一记录互不覆盖；无法自动恢复的冲突统一 `409 + retryable=true`，调用方可安全重试同一幂等请求。`ScoringRecordServiceImpl` 的 `submitScore` 方法注释与 `ScoringRecordController` 注释记录同一契约。

### 4.4 项目、归属校验与统计重算

学生互评独立于评审团。项目创建时仍保存评分人集合 `project_scorer`。管理员确认完整分配后才创建 `project_peer_roster` 和 `project_peer_member`。至少两个作品组和一名评分人。启用后禁止增删作品组和评分人，仍可在首份交分前重新分配。保存名单持项目排他锁并校验版本和首份记录，交分持共享锁并按当前授权校验本组。相同组集合的项目编辑跳过删除重建，避免级联删除历史评分。

个人任务按 `ScoringScope` 过滤。普通项目及仅评审者可评全部组，有归属者排除本组，缺失有效分配则拒绝。管理员读取项目管理视图。评分仍按项目、目标组和用户唯一，不改变统计公式。

- `POST /projects` / `PUT /projects/{id}` → `ProjectServiceImpl`：校验打分标准、时间、创建人/管理员权限、提交配置与恶意规则配置；写项目与小组/评分用户关联；清理相关缓存；当恶意规则变化或项目更新需要时，注册 `afterCommit` 触发 `ProjectMaliciousRebuildTaskService`（异步重算恶意标记与汇总）。
- `GET /projects/{id}` → `ProjectServiceImpl.getProjectDetail` **归属校验（B05）**：`super_admin`/`admin` 可看任意项目；其他角色必须有该项目的 `project_scorer` 记录，否则返回业务 403（先归属校验，再做缓存/存在性判断，非管理员对不存在项目同样 403）。`GET /projects`、`GET /projects/overview`、`POST/PUT /projects/**`、`POST /projects/*/end`、`/projects/*/statistics/**`、`/projects/*/export/**` 仅 admin/super。
- `POST /projects/{id}/end`：按权限结束项目、把 `status` 置为 `ended` 并失效缓存。**已知问题**：`ProjectMapper.endProject` 只更新 `status`/`update_time`，不更新 `end_date`；随后 `reconcileProjectStatuses`（调度器/读路径/数据库事件）按 `start_date`/`end_date` 重新计算状态时，可能把 `end_date` 在未来的已结束项目回写为 `ongoing`（见 §5.4、`docs/security/rbac-matrix.md` §10.10；未修复，需另开 Issue）。
- 状态纠偏：`reconcileProjectStatuses` 由 `CacheMaintenanceScheduler`、读路径与 `update_project_status` 事件触发；`syncStatusByNow` 以 `start_date/end_date` 重算 `not_started/ongoing/ended` 并失效受影响缓存。缓存/事件以时间驱动，但上述 `endProject` 冲突需避免依赖读路径修复。
- 统计读取：`ProjectStatisticsController` → `ProjectStatisticsServiceImpl` 读取项目/小组/指标/评委分布汇总表与评分明细，按项目标准做归一化与异常过滤后返回，或生成 Excel 导出（仅 admin/super）。
- 汇总表由 `ProjectStatisticsSummaryRebuildService` 重建（删除旧汇总 + 重写四张表），异步入口在 `afterCommit` 触发；`ProjectStatisticsSummaryInitializer` 在启动时若四张汇总表全空则按项目回填（`app.statistics.summary.backfill.enabled`，默认 `true`）。
- AI 统计报告由 `ReportSnapshotService` 在工作线程首次处理时从同一只读事务读取评分源表，核对异常标记后冻结统计口径和数据。供应商收到去标识化的候选句和限制说明，只返回候选键。报告正文、附录和 DOCX/PDF 使用本地冻结数据组装。快照中的别名到内部 ID 映射仅保存在本地，保护要求见 [AI 部署说明](deploy/README.md#ai-评分辅助)。

### 4.5 作业提交、AI 评分与教师确认

- `POST /submissions`：`SubmissionServiceImpl.createSubmission` 校验项目启用/允许提交/提交时间窗/是否允许覆盖；用 `FileReceiptVerifier` 校验必需的 project 回执和随答辩材料提交的 ppt 回执（issuer、audience、userId、projectId、fileType、uploadId、`/uploads/` 路径、64 位 SHA-256、size、有效期与签发/过期关系）；写入或更新 `submission_record`（`submit_count` 递增），重置评审相关字段为待评审；提交成功后仅当项目 `enable_ai_scoring=true` 登记 AI 任务。登记在 `afterCommit` 回调中独立事务执行并自行捕获异常，不阻塞提交、不在请求线程调用模型。**既有行为（未改）**：提交接口未限制仅 `normal` 角色提交，评审/管理员也可作为提交人（数据归属由 `userId` 强制保证）；若产品要求仅学生提交需另行确认（见 `docs/security/rbac-matrix.md` §10.12）。
- 项目的 `submission_ppt_mode` 控制答辩材料。必交时必须附上，选交可省略，不收取时禁止附上。覆盖提交整组写入或清空四个附件字段。AI 只读本次材料，并在缺少答辩材料时提醒教师核实现场表现。
- `POST /submissions/callback` 只兼容必交模式下已有完整答辩材料的记录，仅接受同文件通知。Controller 强制把 `request.userId` 覆盖为当前登录用户 ID，再交给 `SubmissionServiceImpl.handleUploadCallback`，只允许操作当前用户自己的提交记录（防止越权写他人提交）。
- AI 评分任务：`SubmissionGradeJobs` 以 `submission_id` 定位 `ai_submission_grade`，按提交版本摘要去重并在覆盖提交时取消旧排队运行。`SubmissionGradeWorker` 在独立线程池领取任务，经租约栅栏调用 `SubmissionContentExtractor`（复用下述附件读取层，校验哈希与大小后解析）和 `AiSubmissionGrader`，输出写入 `submission_score(scorer_type='ai', is_final=0)`。模型只拿到项目/标准/提交说明/提取文本，不拿账号、学号或上传路径；输入声明为待评数据并拒绝提示词指令，输出经结构、指标完整性、范围和两位小数校验、服务端汇总总分。失败状态记录安全错误码而不泄露上游正文。功能另用 `SUBMISSION` 分钟请求与每日 Token 额度。
- 教师列表通过 `SubmissionGradeJobs.attachSummaries` 批量读取当前版本的 AI 总评。详情按标准快照展示指标，旧结果按原指标 ID 补齐可匹配的分类。
- 附件由 `GET /submissions/{submissionId}/files/{fileType}` 提供。服务核对归属或项目评审权限后，`SubmissionStorage` 按路径读取。旧路径默认访问本地只读目录并拒绝穿越和符号链接。全量校验后可通过 `SUBMISSION_LEGACY_STORAGE=s3` 切换为按数据库 SHA-256 读取历史对象，保留原路径及评分版本并停止接收本地回执。保留前缀 `/uploads/objects/` 只接受约定的 v1 对象键，启用 S3 时由专用只读账号流式下载至临时文件。两者都校验大小与 SHA-256，从校验过的句柄发送。详见[切换和恢复手册](deploy/rustfs/README.md)。
- 教师评分接口：`GET /submissions/grading-list`、`GET /submissions/grading-stats`、`GET /submissions/{id}`、`GET /submissions/{id}/ai-score`、`POST /submissions/{id}/score`（草稿）、`PUT /submissions/{id}/score/finalize`、`POST /submissions/{id}/return`。仅 `admin/super_admin/scorer` 可访问，且 `scorer` 只能访问分配给自己的项目；AI 参考分需状态 `READY` 且 `input_hash` 与当前提交版本一致才返回。教师确认最终分才写 `submission_record.final_score/reviewer_id/review_comment/reviewed_at/status=scored`；草稿不改最终分，学生 `/submissions/my/score` 只能看到教师确认后的成绩。AI 参考分 `is_final` 恒为 0。
- AI 运行配置界面：`GET/PUT /admin/ai-settings` 仅 `super_admin`；`AiSettingsService` 在启动时及每约 5 秒比较 `ai_settings.revision` 加载数据库配置（无记录则沿用环境变量），保存后实时更新 `AiProperties` 并调用 `SubmissionGradeWorker/ReportWorker.ensureStarted()`。API Key 只写不读，优先使用 `APP_SETTINGS_ENCRYPTION_KEY`（回退非占位 `JWT_SECRET`）AES-GCM 加密；接口与审计不返回/记录明文或密文。工作线程数需重启完全生效；上传目录与报告异常阈值仍由环境变量管理。
- 读取接口仅返回当前用户自己的提交/成绩/历史（跨用户访问返回 404，B05 矩阵测试验证）；除上述教师评分接口外，`/submissions/**` 对所有已认证角色开放（`SecurityConfig` 仅要求认证）。教师评分接口的角色限制在 `SecurityConfig`，项目归属与资源归属在 `SubmissionGradingServiceImpl` 校验。

### 4.6 监控与 SSE

- `/admin/monitor/*`、`/admin/menus/**`、`/actuator/**` 仅 `ROLE_super_admin` 可访问；未认证访问返回 401（`/actuator/**` 视为受保护路由，不是 404）。`/admin/sessions/**`、`/admin/online-users/**`、`/admin/users/**` 与其余 `/admin/**` 开放给 admin/super（`admin` 不可踢 `super_admin` 会话，见 §5.1）。
- `/admin/monitor/stream` 返回 `SseEmitter`（`text/event-stream`，`X-Accel-Buffering: no`）；`SystemMonitorServiceImpl` 用 `ScheduledExecutorService`（2 线程）推送 JVM/OS/数据源/Redis 等指标。`TokenAuthenticationFilter` 仅对该**精确路径**接受 `?accessToken=`（EventSource 无法自定义请求头；请求同时带 `Authorization` 头时优先头）；其他路径忽略查询参数令牌，且查询参数令牌不适用于未认证的 SSE 以外接口。`?accessToken=` 可能进入 nginx/代理访问日志，生产应脱敏/禁用查询串日志（接受风险，见 `docs/security/rbac-matrix.md` §10.4；未改机制）。
- `/admin/monitor/logs` 从 `RecentWarnErrorLogStore` 读取最近 WARN+ 日志（最多 5 条，进程内内存，重启丢失）。

- **故障诊断现状**：`/admin/monitor/health` 返回 `overallStatus`（UP/DEGRADED/DOWN）+ `datasourceStatus`/`redisStatus` + 摘要；`/admin/monitor/datasource`、`/admin/monitor/redis` 提供状态、错误摘要（≤120 字符）、脱敏配置与连接池/Ping；`/actuator/health` 原生 `{"status":"UP"}`（不展开组件）；均仅 `super_admin`。DB/Redis `DOWN`/`DEGRADED` 分支未做故障注入实测；Schema 版本由 `flyway_schema_history`/启动日志确认，未结构化为监控字段。构建/部署版本见 `overview.appVersion`（`APP_VERSION`）。详见 [docs/operations/observability.md](./docs/operations/observability.md)。
- **请求 ID 边界**：仅 HTTP 请求线程有 MDC；`@Async` 重算、调度任务、SSE 推送线程日志无 requestId；`/admin/monitor/logs` 内存缓冲不含 requestId；无跨服务 traceId/文件 appender。

## 5. 认证、会话与权限约定

### 5.1 Spring Security 授权规则（`SecurityConfig` 实测，B05 收紧后）

> 完整接口×角色矩阵、状态码与测试映射见 [docs/security/rbac-matrix.md](./docs/security/rbac-matrix.md)（B05 #30）；下表为源码顺序摘要。

| 顺序 | 路径匹配 | 规则 |
|---|---|---|
| 1 | `POST/GET/...` `/auth/login`、`/auth/logout`、`/auth/refresh` | `permitAll()`（登出仍需携带 `Authorization` 头并由 Controller/Service 校验；刷新需 body `sid` + Cookie；`/auth/me`、`/auth/routes`、`/auth/sessions/me` 不在放行名单，需认证） |
| 2 | `/actuator/**`、`/admin/monitor/**`、`/admin/menus/**` | `hasAnyAuthority("ROLE_super_admin")` |
| 3 | `/admin/sessions`、`/admin/sessions/**`、`/admin/online-users`、`/admin/online-users/**`、`/admin/users/**`、`/admin/**` | `hasAnyAuthority("ROLE_admin", "ROLE_super_admin")` |
| 4 | `PUT /users/me/password`（所有 HTTP 方法中仅该精确方法+路径） | `authenticated()`（所有已认证角色可改自己密码） |
| 5 | `/users/**`、`/reviewer-groups/**`、`/groups/**`、`/statistics/**` | `hasAnyAuthority("ROLE_admin", "ROLE_super_admin")` |
| 6 | `GET /scoring-standards/overview`、`POST /scoring-standards`、`PUT /scoring-standards/**` | `hasAnyAuthority("ROLE_admin", "ROLE_super_admin")` |
| 7 | `GET /projects`、`GET /projects/overview`、`POST /projects`、`PUT /projects/**`、`POST /projects/*/end`、`/projects/*/statistics/**`、`/projects/*/export/**` | `hasAnyAuthority("ROLE_admin", "ROLE_super_admin")` |
| 8 | `GET /submissions/my/score`（须先于下一条匹配） | `authenticated()` |
| 9 | 作业评分路径 `/submissions/grading-list`、`/submissions/grading-stats`、`/submissions/*/ai-score`、`/submissions/*/score/**`、`/submissions/*/score`、`/submissions/*/return` 等 | `hasAnyAuthority("ROLE_admin", "ROLE_super_admin", "ROLE_scorer")`（项目归属在服务层复验；`GET /submissions/{id}` 在服务层校验） |
| 10 | 其余所有请求（含 `/projects/authorized`、`GET /projects/{id}`、`/projects/{id}/groups`、`/projects/{id}/records`、`GET /scoring-standards/**`、`/scoring/**`、其余 `/submissions/**`、`/auth/me`、`/auth/routes`、`/auth/sessions/me`） | `authenticated()` |

- **CORS 预检**：`SecurityConfig` 启用 `.cors(withDefaults())` 复用 `CorsConfig`；`OPTIONS` 预检在鉴权前处理（允许来源 200、不允许来源 403）；实际跨域请求按允许来源返回 CORS 头。`app.cors.allowed-origins=*` 会退化为 `allowedOriginPatterns("*")` + 凭据，生产禁止 `*`。
- Session 策略 `STATELESS`；CSRF 禁用（依赖 Bearer Token + HttpOnly Refresh Cookie + CORS 白名单 + `SameSite`/`Secure`）。授权头/`accessToken` 规则见 §5.2/§5.3；未知路由 404 见 §4.1。
- 角色取值：`super_admin`、`admin`、`scorer`、`normal`；`TokenAuthenticationFilter` 每请求以 DB 角色映射 `ROLE_<role>` authority。
- **Service 归属/业务校验（安全层之外）**：`GET /projects/{id}`（管理员或已分配 `project_scorer`）、`/projects/authorized`、`/projects/{id}/groups`、`/projects/{id}/records`、`/scoring/**`（评分用户必须为 `project_scorer`、只能操作自己的评分）、`/submissions/**`（仅本人的提交/成绩/回调）、用户自助接口与管理员防越权（`admin` 不可创建/修改/设为/删除 `super_admin`、不可删除其他 admin、不可踢 `super_admin` 会话）。`docs/security/rbac-matrix.md` §3–§5 有逐接口矩阵。
- **已知服务层直调残留（未修）**：`ReviewerGroupServiceImpl` list/detail、`MenuServiceImpl.isAdmin`、`GroupServiceImpl.getAllGroups` 仍沿用旧角色判断；HTTP 层已由 `SecurityConfig` 收紧，但直接调用 Service 无保护（纵深防御待改进，rbac-matrix §10.11）。
- `admin` 可访问 `/admin/sessions/**`、`/admin/online-users/**` 并查看/踢其他会话；仅禁止操作 `super_admin`（包含踢其会话）。`/actuator/**`、`/admin/monitor/**`、`/admin/menus/**` 仅 `super_admin`。

### 5.2 会话与令牌的 Redis 键（`AuthSessionStore`）

| Key | 类型 / TTL | 用途 |
|---|---|---|
| `auth:session:{sid}` | Hash；TTL=`jwt.refresh-seconds`（默认 604800s/7 天） | 会话主体：`sid`、`userId`、`username`、`role`、`ip`、`device`、`loginLocation`、`loginAt`、`lastActiveAt`、`status`、`accessJti`、`accessExp` |
| `auth:user:sessions:{userId}` | Set；TTL 同 refresh | 用户所有 `sid` 集合，用于会话列表、踢下线、限制并发会话 |
| `auth:refresh:{sid}` | Hash；TTL 同 refresh | `tokenHash`（refreshToken 的 SHA-256）、`tokenId` |
| `auth:blacklist:access:{jti}` | String；TTL=Access Token 剩余秒数 | 登出/踢下线/refresh 轮换后使旧 Access Token 立即失效 |
| `auth:user:tokenVersion:{userId}` | String 计数（无显式 TTL） | 用户级令牌版本；`bumpTokenVersion` 后旧 Token 全部失效（删除用户/禁用等场景） |
| `auth:online:userIds` | ZSet（member=userId，score=最近活跃毫秒时间戳） | 在线用户索引；`online-active-window-seconds` 默认 300s 内视为活跃 |
| `auth:online:summary:user:{userId}` | String；TTL 30s | 在线用户摘要缓存 |
| `auth:menu:version` | String（持久） | 路由缓存版本号；菜单变更时递增 |
| `auth:routes:role:{role}:schema:v2:v{version}` | String(JSON 序列化)；TTL 3600s | 角色路由树缓存 |

Access Token 为 JWT（HS256，`jwt.secret`/`jwt.issuer`，`access-seconds` 默认 14400s/4h），`sub`=userId，claims 含 `username`、`role`、`sid`、`type=access`、`tokenVersion`、`jti`。**JWT 本身不是唯一凭据**：`RedisToken.getUserIdByToken` 还会校验黑名单、会话存在、`sub` 与 `session.userId` 一致、`tokenVersion` 一致；`TokenAuthenticationFilter` 在其后**每请求查询 DB `sys_user`**（不存在/停用/已删除不认证，角色以 DB `role` 为准，JWT `role` 仅作签发时声明）。因此删除会话、递增版本、拉黑 `jti`，或直接在 DB 停用/删除/改角色，均可即时撤销/改变权限。

会话撤销入口：

- 登出：`AuthServiceImpl.logout` → `RedisToken.deleteToken`（删会话/刷新记录、移除用户会话、拉黑当前 `jti`、重建在线索引），并清 Refresh Cookie。
- 刷新轮换（B05）：`AuthServiceImpl.refresh` 签发新 access/refresh 时把旧 access `jti` 写入黑名单（TTL=旧 token 剩余有效期）；refresh 不匹配/重放或 DB 用户失效/tokenVersion 不一致时撤销整个 `sid` 会话并清在线索引（严格单次轮换，见 §5.3）。
- 管理员踢单会话/踢全部：`AuthServiceImpl.kickSession` / `kickAllSessions`（校验管理员身份；`admin` 不可操作 `super_admin` 会话）——删除会话/refresh、逐个会话拉黑 access `jti`、移除用户会话并重建在线索引；`kickAll` 不递增 tokenVersion（旧 access 已按各会话拉黑、refresh 已删除，token 校验还会因会话缺失/版本校验失败而拒绝）。
- 用户禁用/删除/改密/角色变更等：`UserServiceImpl` → `AuthSessionStore.bumpTokenVersion` + `clearUserSessions`（旧 access/refresh 均因版本/会话失效）；`refresh` 还会校验 DB 启用/删除/角色，因此 DB 直接变更也立即生效。

> `RedisKeyUtil.TOKEN_PREFIX = "auth:token:"` 与 `RedisToken.saveToken` 为遗留占位（当前实现不再使用）；新增代码请使用 `AuthSessionStore` 的 `auth:*` 键与 `RedisKeyUtil` 的缓存键，不要复用遗留键。

### 5.3 Refresh Cookie 与路径约定

- `auth.refresh-cookie.*`（`AUTH_REFRESH_COOKIE_*`）：`name` 默认 `refreshToken`；`path` 默认 `/api/v1/auth/refresh`；`http-only=true`；`secure=true`；`same-site=None`；`max-age-seconds=604800`。刷新成功轮换新 Cookie；登录失败不写 Cookie；刷新失败/登出清除 Cookie（`Max-Age=0`）。
- Cookie 值来自 `LoginResponseVO`/`RefreshResponseVO` 的 `refreshToken` 字段，该字段标注 `@JsonIgnore`，**不进入响应体**；服务端只保存 SHA-256 哈希（`auth:refresh:{sid}.tokenHash`）。
- 默认 `path=/api/v1/auth/refresh` 假设公网/前端通过反向代理把 `/api/v1/**` 转发到后端（开发环境 Vite 会 rewrite 去掉 `/api/v1`）。**若后端直接以根路径暴露**，应把 `AUTH_REFRESH_COOKIE_PATH` 设为 `/auth/refresh`，否则浏览器不会在刷新请求上发送 Cookie。
- `SameSite=None` 必须配合 `Secure=true`（HTTPS）；纯 HTTP 内网部署需按浏览器行为调整为 `Lax`/`Strict` 或明确使用 HTTPS 终止。
- 前端需在刷新请求上开启 `withCredentials` 并携带 `sid`；登录/刷新响应中的 `sid` 由前端持久化供刷新使用。刷新为严格单次轮换（无宽限期），并发/多标签刷新需前端串行化（当前 `request.js` 用 `refreshPromise`），否则后到请求会被判定为重放并撤销会话（rbac-matrix §10.1 接受风险）。
- 刷新校验链（B05）：`matchRefreshToken` → DB 用户存在/启用/未删除 → DB 角色签发 → 会话 `tokenVersion == 当前版本` → 轮换并拉黑旧 access `jti`；任一失败清理会话并返回 401。

### 5.4 已知边界、接受风险与未验证项（B05 后）

> 完整清单、理由与测试/代码位置见 [docs/security/rbac-matrix.md](./docs/security/rbac-matrix.md) §10（接受风险/设计取舍）与 §11（未验证/未覆盖）；以下为摘要，**均未修复/未验证，不得写成已修复**。

- **严格单次 refresh 轮换**：无宽限期；旧 refresh 重放会撤销整个会话。多标签/并发刷新若未串行化可能触发重登（前端已 `refreshPromise`；后续可评估 grace period/双 token 窗口）。
- **管理员会话可见性与同级操作**：`admin` 可查看会话/在线用户（含 IP/设备/位置）并踢普通用户及其他 `admin` 会话；仅禁止踢 `super_admin`；`admin` 可重置非 `super_admin` 用户密码（含其他 admin）；`admin` 仍可管理其他 admin 账号（除删除/改角色/提权限制）。
- **SSE 查询参数令牌**：仅 `/admin/monitor/stream` 接受 `?accessToken=`；可能出现在代理访问日志/浏览器历史；建议脱敏日志并长期评估一次性 SSE ticket。
- **CORS/CSRF**：`app.cors.allowed-origins=*` 会退化为反射任意来源 + 凭据，生产禁止；CSRF 关闭依赖 Bearer + HttpOnly Refresh Cookie + CORS 白名单 + `SameSite`/`Secure`；若允许来源被攻破或存在 XSS，Cookie/令牌仍可能被利用。
- **默认占位密钥**：`JWT_SECRET`、`FILE_RECEIPT_SECRET` 默认值仅本地开发用；生产必须通过环境变量覆盖为强随机值（`FileReceiptVerifier` 启动校验 ≥32 字符）。生产实际 env/Cookie/HTTPS/nginx/LXC 行为未在本次验证。
- **代理信任边界**：`app.security.trusted-proxies` 默认回环+私网（适配 Docker/LXC nginx）；若后端端口可能被不可信内网客户端直达，应通过 `APP_SECURITY_TRUSTED_PROXIES` 收窄为仅反代地址；伪造头仅影响登录审计 IP/位置，不影响认证授权。
- **登录/刷新无限流**：未做暴力破解限流/账号锁定（建议网关/应用层后续补充）。
- **服务层直调残留**：`ReviewerGroupServiceImpl` list/detail、`MenuServiceImpl.isAdmin`、`GroupServiceImpl.getAllGroups` 旧角色判断在 HTTP 层已收紧但直接调用不受保护；`/submissions` 未限制仅 `normal` 提交（评审/管理员也可提交，属既有行为）。
- **`endProject` / `reconcileProjectStatuses` 冲突**：`endProject` 只改 `status`、不改 `end_date`，后续纠偏可能按 `end_date` 回写状态（需另开 Issue 修复，见 §4.4）。
- **Actuator**：仓库未自定义 `management.*` 暴露；非 `health` 端点默认未暴露/未验证，如需暴露须同时评估安全规则；`/actuator/health` 返回原生 `{"status":"UP"}` 且要求 `super_admin`，未认证为 401。
- **日志脱敏边界**：`AuthController` 登录/刷新/登出已移除 `@LogRecord`；其他 `@LogRecord` 经 `SensitiveDataMasker` 脱敏；测试环境 MyBatis SQL 走 stdout（`StdOutImpl`），生产应保持 `com.eval.gameeval` 非 DEBUG 或确认 SQL 参数日志不落盘。
- 密码仅以 BCrypt 哈希存储；`AdminInitializer` 仅在 `sys_user` 为空时创建初始账号（`password-hash` 优先，生产用哈希并关闭/移除初始口令环境变量）。

## 6. 缓存约定

### 6.1 实现机制

- 启用 `@EnableCaching`，但当前业务**未使用** `@Cacheable`/`@CacheEvict` 注解；缓存由 `util/*CacheUtil` 封装 `RedisBaseUtil` 显式读写，属于 Cache-Aside（先读缓存，未命中查库并回填；写路径主动失效）。
- 键常量与 TTL 统一定义在 `util/RedisKeyUtil.java`；`RedisBaseUtil` 提供 `set/get/delete/hasKey/increment/setPersistent`，内部捕获 Redis 异常并记录日志（返回 `false`/`null` 而非抛出，缓存故障时业务降级到数据库）。
- 值序列化：`RedisConfig` 的 `RedisTemplate` 使用 `StringRedisSerializer` 做 key/hashKey、`GenericJackson2JsonRedisSerializer` 做 value/hashValue，开启受限默认类型（`@class`），仅允许本项目与 `java.lang/java.math/java.time/java.util` 类型，避免任意反序列化。
- 空值缓存：标准/项目详情提供 `:null` 键（TTL 300s）防止缓存穿透（`StandardCacheUtil.cacheNull/isNullCached`、`ProjectCacheUtil.cacheProjectNull/isProjectNullCached`）。

### 6.2 业务缓存键与 TTL（`RedisKeyUtil`）

| 缓存 | 键格式 | TTL |
|---|---|---|
| 打分标准列表 | `scoring:standard:list` | 1800s（30min） |
| 打分标准详情 / 空值 | `scoring:standard:{id}` / `scoring:standard:{id}:null` | 3600s / 300s |
| 项目列表 | `project:list:{status}:{isEnabled}:{keywords}:{page}:{size}` | 300s |
| 项目详情 / 空值 | `project:detail:{id}` / `project:detail:{id}:null` | 3600s / 300s |
| 用户授权项目 | `project:authorized:{userId}...`（含分页/条件） | 600s |
| 项目小组 | `project:groups:{projectId}` | 1800s |
| 项目统计缓存 | `project:statistics:{projectId}` | 120s |
| 恶意重算任务状态 | `project:malicious:rebuild:task:{projectId}` | 600s |
| 用户项目打分页 | `scoring:record:page:{projectId}:{userId}:{malicious}:{page}:{size}` | 300s |
| 用户打分概览 | `scoring:overview:user:{userId}` | 120s |
| 在线用户摘要 | `auth:online:summary:user:{userId}` | 30s |
| 平台统计 | `statistics:platform:overview` | 300s |
| 各领域概览 | `overview:user`、`overview:scoring-standard`、`overview:project`、`overview:group`、`overview:reviewer-group`、`overview:online-user` | 300s |

### 6.3 失效、预热与纠偏

- **写路径失效**：各业务 Service 在成功写入后调用对应 CacheUtil 清理（如项目列表/详情/统计/授权项目、标准列表/详情、评分页/概览），并清理相关概览缓存。跨用户影响（例如项目/小组/评审组变化）需同时清理受影响用户的项目授权/评分缓存。**评分提交（B02–B04）**：用户项目打分页（`scoring:record:page:*`）、打分概览（`scoring:overview:user:*`）与项目统计缓存（`project:statistics:*`）的清理由 `ScoringRecordServiceImpl` 注册在事务 `afterCommit` 执行；回滚/提交失败不清理；清理后触发统计汇总重建与恶意标记重算（`afterCommit`）。
- **定时预热**：`CacheMaintenanceScheduler.warmupGlobalHotCaches()` 按 `app.cache.scheduler.warmup.*`（默认 `fixed-delay-ms=300000`/5min，`initial-delay-ms=45000`）预热项目默认列表、标准列表、平台统计与各概览；可由 `app.cache.scheduler.enabled` / `app.cache.scheduler.warmup.enabled` 关闭（测试环境已关闭）。
- **状态纠偏**：`CacheMaintenanceScheduler.reconcileProjectStatusAndInvalidateCaches()` 按 `app.cache.scheduler.reconcile.*`（默认 120000ms/2min，initial 30000ms）调用 `ProjectServiceImpl.reconcileProjectStatusesByScheduler()`，按当前时间修正项目 `status` 并失效相关缓存；同时数据库事件 `update_project_status` 每日执行同样的状态同步（见 §8）。
- **路由缓存版本**：`MenuServiceImpl` 在菜单变更时调用 `MenuRouteCacheUtil.bumpMenuRoutesVersion()` 递增 `auth:menu:version`，新版本号进入新键，旧键按 TTL 自然淘汰。

### 6.4 缓存一致性约束

- Redis 中除 `auth:*` 会话/令牌/在线索引外，其余均为**派生缓存**，可随时丢弃并由 MariaDB 重建；不得把 Redis 作为业务数据的唯一来源。
- Redis 丢失/清空：所有用户需重新登录（会话、Refresh、tokenVersion、黑名单全部消失）；路由与业务缓存自动回源重建；**在线用户索引**由登录/访问重建。数据库数据不受影响。
- 缓存键或 TTL 变更必须同步更新 `RedisKeyUtil`、相关 CacheUtil、失效点与预热/纠偏逻辑，并补充缓存一致性测试。
- 缓存故障不应导致写业务失败（`RedisBaseUtil` 捕获异常），但会话读写依赖 Redis，Redis 不可用时认证失败。

## 7. 异步重算与事务约定

### 7.1 事务约定

- 所有多表写操作在 Service 实现上声明 `@Transactional(rollbackFor = Exception.class)`（当前实测覆盖：`UserServiceImpl`、`ProjectServiceImpl`、`GroupServiceImpl`、`ReviewerGroupServiceImpl`、`ScoringStandardServiceImpl`、`ScoringRecordServiceImpl`、`SubmissionServiceImpl`、`MenuServiceImpl`、`ProjectStatisticsSummaryRebuildService`、`ProjectMaliciousRebuildTaskService` 等写路径；`AuthServiceImpl` 视方法而定）。
- 事务方法内**不得捕获异常后正常返回/返回错误 `ResponseVO`**，否则 Spring 无法回滚；需要返回业务错误时抛出 `BusinessException`（`submitScore` 在 B02 已改为异常传播，由 `GlobalExceptionHandler` 转统一响应并回滚），或在事务外层处理/显式 `setRollbackOnly`。
- 非法请求（参数/归属/状态/评分集合/精度不合法）必须在任何写库操作之前完成校验，保证“非法请求零数据库变更”（B03 已落地；`submitScore` 校验段全部只读）。
- 数据库约束是最终防线：唯一键（如 `scoring_record.uk_project_group_user`、`project_group.uk_project_group`、`project_scorer.uk_project_user`、`sys_user.uk_username_token`）与外键用于兜底并发/脏数据；`submitScore` 以 `project_group` 行锁 + `SELECT ... FOR UPDATE` 串行化，并把唯一键冲突/无法恢复的并发冲突转为 `ScoringConflictException`（`409 + retryable=true`）；其他 Service 的约束冲突仍需转为明确业务错误（B04 已落地评分路径）。
- 事务提交后再触发外部副作用（异步任务、缓存清理等）使用 `TransactionSynchronizationManager.registerSynchronization(...afterCommit...)`；`ScoringRecordServiceImpl`（缓存清理、汇总重算、恶意标记重算）与 `ProjectServiceImpl`（恶意标记重算）已采用；评分路径的 `runAfterCommitSafely` 对各项副作用相互隔离（提交后失败仅记录日志）。非事务上下文则直接执行。
- 自调用注意：`@Transactional`/`@Async` 依赖 Spring 代理，同类内部直接调用不会重新开启事务/异步。`ProjectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummaryAsync` 自身标注 `@Async + @Transactional`，内部调用 `rebuildProjectStatisticsSummary` 时依赖外层已开启的异步/事务上下文。Issue #46 起，`rebuildProjectStatisticsSummary` 在事务首位调用 `ProjectMapper.lockProjectByIdForUpdate`（项目行 `SELECT ... FOR UPDATE`）串行化同项目重建：`@Async` 位于最外层，异步线程事务持有项目锁至提交/回滚；恶意任务经注入代理同步调用进入独立事务；项目不存在/已逻辑删除时锁查询返回 `null` 并跳过重建。项目行锁期间，引用 `project` 的子表写入（评分 `scoring_record`、`project_group`、`project_scorer`、`submission_record` 等，外键校验需父行共享锁）与项目编辑（`updateProject` 更新 `project` 行）会短暂等待；不同项目仅在项目行锁层面不互斥，摘要表共享索引上的并发/间隙锁未单独实测。既有锁序反转（评分写入先锁 `project_group` 再经外键等父项目行；`updateProject` 先更新 `project` 行再操作 `project_group` 等子表）非本次变更引入、未修复；大项目/长重建的 `innodb_lock_wait_timeout` 风险未验证（详见 `docs/operations/statistics-consistency.md` §6.2 第 11 项）。

### 7.2 异步任务

| 任务 | 入口 | 触发 | 重试/状态 | 失败影响与兜底 |
|---|---|---|---|---|
| 项目恶意标记重算 | `ProjectMaliciousRebuildTaskService.rebuildProjectMaliciousFlagsAsync`（`@Async`） | 评分提交/项目配置变更后 `afterCommit` | 最多 2 次尝试；每次尝试更新 Redis `project:malicious:rebuild:task:{projectId}` 为 `RUNNING`/`SUCCESS`/`FAILED`（TTL 600s）；成功后清项目统计缓存并触发统计汇总重建 | 失败只记录日志/任务状态；无持久化重试队列，进程重启丢失；兜底为再次提交/更新项目或调度/回填触发 |
| 统计汇总重建 | `ProjectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummaryAsync`（`@Async` + `@Transactional`） | 评分提交 `afterCommit`（缓存清理后）/恶意重试同步调用 | 先锁项目行（`SELECT ... FOR UPDATE`）串行化同项目重建，再删除并重写 4 张汇总表；失败抛异常并记录日志，无自动重试 | 汇总表只是可重建派生数据；历史数据可在后续写入或启动回填/人工重建恢复；同项目并发重建不再因 DELETE/INSERT 摘要表死锁（Issue #46） |
| AI 统计报告 | `ReportWorker` → `ReportLeases` | 管理员受理生成或显式重试 | MariaDB 持久排队。工作线程通过租约领取任务，校验持有者和令牌后写回结果 | 到期任务可收尾。未确认计量的调用保留占用，禁止自动补发；已完成报告固定使用冻结快照 |
| 统计汇总启动回填 | `ProjectStatisticsSummaryInitializer`（`ApplicationRunner`） | 启动时，四张汇总表全空才执行 | 逐项目调用同步 `rebuildProjectStatisticsSummary`；`app.statistics.summary.backfill.enabled` 默认 `true` | 已有任一汇总行则跳过（不覆盖）；如需全量重建应走明确运维/接口流程而非依赖启动回填 |

- `@EnableAsync` 未自定义 `TaskExecutor`，使用 Spring Boot 默认异步执行器；`@EnableScheduling` 未自定义调度线程池，`CacheMaintenanceScheduler` 的两个 `@Scheduled(fixedDelayString=...)` 方法串行/默认调度执行，异常在方法内捕获记录，避免单个任务异常中断调度。
- 恶意标记重算的状态仅存 Redis 且会过期。AI 统计报告的任务与审计状态保存在 MariaDB。
- 备份恢复后 Redis 任务状态与缓存可能落后于数据库：恢复 MariaDB 后应清空/重建缓存（或等待 TTL/预热），并视需要重新触发统计汇总与恶意标记重算（见 `docs/operations/backup-restore.md`）。

## 8. 数据模型与 Schema 约定

**权威来源**：`deploy/shared/mariadb/01-schema.sql`（28 张业务表、菜单与角色菜单种子及 `update_project_status` 事件。应用启动后 Flyway 另建 `flyway_schema_history`，库内共 **29** 张表）是全新安装的权威 Schema；`deploy/lxc-multi-ct/ct-mariadb/01-schema.sql` 为同步副本（2026-12-23 实测 `diff` 为空）。历史脚本 `src/main/resources/db/sql.sql`、`testSql.sql`、`sqlScheduler*.sql` 与 `db/devDataTransfer/*.sql` 已标为历史/废弃，不再作为初始化或迁移来源（见 `src/main/resources/db/README.md`、`devDataTransfer/README.md`）。

**版本化迁移（B07 #31）**：引入 Flyway 11.8.2（`flyway-core` + `flyway-mysql`），迁移脚本位于 `src/main/resources/db/migration/`：`V1__baseline_schema.sql` 是空库基线，`V2__upgrade_from_legacy_deploy_schema.sql` 补齐旧版 deploy schema。V3 新增 AI 运行、调用和预算三张审计与计量表，V4 新增可空的 `scoring_indicator.rubric_levels` JSON 列，V5 新增 `ai_statistics_report` 与运行表的报告关联和租约令牌字段，V6 新增互评名单与成员两表，V7 新增作业 AI 评分任务表 `ai_submission_grade`、`submission_score.ai_confidence/ai_reasoning` 列及学生「提交作业」与教师「作业评分」菜单，V8 新增 AI 运行配置表 `ai_settings`（单行，API Key 以 AES-GCM 密文保存）及超管「AI 配置」菜单。V9 增加分业务输出、超时和输入上限列。V10 为项目增加答辩材料提交方式，提交记录允许省略答辩材料。`application.yml` 配置：`spring.flyway.enabled=${FLYWAY_ENABLED:true}`、`locations=classpath:db/migration`、`baseline-on-migrate=true`、`baseline-version=1`、`validate-on-migrate=true`、`clean-disabled=true`。

- 空库由 Flyway 从 V1 起依次执行到当前版本。
- 已有库若尚无迁移历史，Flyway 以 `baseline-version=1` 记录基线，再执行 V2 及后续迁移。最新安装 SQL 已含 V3+ 片段，Flyway 会幂等执行并记录这些版本。
- `docker-single` 的 MariaDB 首次启动仍由 initdb 导入 `01-schema.sql`，后端启动时 Flyway 记录基线 V1 并执行 V2 及后续迁移。`deploy/test` 测试库同样先用 `deploy/test/init-test-db.sh` 导入安装 SQL，再由应用启动 Flyway。
- 迁移需要应用账号具备相应 DDL/`EVENT` 权限；B07 建议的迁移账号/运行账号拆分与权限以 `docs/operations/database-migration.md` 为准。`FLYWAY_ENABLED=false` 仅用于排障/特殊迁移，正常发布不要关闭。
- 迁移机制、升级/失败恢复、验证记录与权限建议以 `docs/operations/database-migration.md`、`deploy/shared/mariadb/README.md` 与 `docs/adr/0002-schema-authority-and-migrations.md` 为准；新增结构变更使用 `V{N}__*.sql` 并同步权威 schema、LXC 副本、测试夹具与文档；一致性检查用 `./deploy/shared/mariadb/check-schema-sync.sh`（校验 shared/LXC 副本、V1/V2 摘要与建库头部之后的 V1 原文及 V3+ 安装片段）。 CI（`.github/workflows/ci.yml`）已在初始化测试库前运行该检查（2026-12-23 已接入）。

数据约定：

- **软删除**：`sys_user`、`project`、`project_group_info`、`reviewer_group`、`sys_menu` 等使用 `is_deleted`（0/1）。`sys_user` 额外使用 `delete_token`：活跃记录为 0，删除时置为记录 ID，配合 `uk_username_token(username, delete_token)` 允许同名用户删除后重建。MyBatis-Plus 全局逻辑删除字段配置为 `is_deleted`（`logic-delete-value=1`）。
- **唯一性与外键**：`scoring_record.uk_project_group_user(project_id, group_info_id, user_id)` 保证每用户对每项目每小组仅一条评分记录；`project_group.uk_project_group`、`project_scorer.uk_project_user` 防重复关联；`sys_role_menu.uk_role_menu` 防重复授权；外键大量使用 `ON DELETE RESTRICT/CASCADE`，删除/禁用逻辑在 Service 层先做引用校验。
- **统计汇总表**：`project_statistics_project_summary`、`project_statistics_group_summary`、`project_statistics_indicator_summary`、`project_statistics_scorer_distribution_summary` 为派生汇总数据，可由 `ProjectStatisticsSummaryRebuildService` 重建；不要手工只改汇总表而不重建。
- **项目状态**：`project.status` 取值 `not_started`/`ongoing`/`ended`，按 `start_date`/`end_date` 与当前时间计算；数据库事件 `update_project_status`（每日执行）与 `CacheMaintenanceScheduler` 定时纠偏共同维护；`deploy/docker-single/docker-compose.yml` 为 MariaDB 传入 `--event-scheduler=ON`；LXC 原生 MariaDB 需在服务配置中启用 `event_scheduler=ON`。**已知冲突**：`endProject` 只改 `status` 不改 `end_date`，纠偏按 `end_date` 计算可能把已结束项目回写为 `ongoing`（见 §4.4/§5.4，未修复）。
- **事件管理**：`deploy/README.md` 记录了查看/暂停/恢复/调整 `update_project_status` 的 SQL；修改事件定义时需同步更新 schema 与部署文档。

## 9. 部署与运行要点

### 9.1 启动初始化顺序与副作用

0. **Flyway 迁移**：数据源初始化后、`ApplicationRunner` 之前执行 `classpath:db/migration`（空库执行完整迁移链，已有库执行待迁移版本）；`FLYWAY_ENABLED=false` 时跳过（仅排障/特殊迁移，需确保 Schema 已由外部迁移完成）。
1. `AdminInitializer`（`app.admin.init.enabled`，默认 true）：仅当 `sys_user` 为空且提供了 `username` 与 `password`/`password-hash` 时创建初始账号；`password-hash` 必须是 `$2a$/$2b$/$2y$` 开头的 BCrypt；并发启动遇到 `DuplicateKeyException` 会跳过。**已有用户时不会修改/重置任何账号**。
2. `ProjectStatisticsSummaryInitializer`（`app.statistics.summary.backfill.enabled`，默认 true）：四张汇总表全空时逐项目回填。
3. `CacheMaintenanceScheduler`：按 `app.cache.scheduler.*` 延迟启动纠偏与预热；测试/低资源环境可通过 `APP_CACHE_SCHEDULER_ENABLED=false` 关闭。
4. Web 服务监听 8080；容器健康检查/编排依赖见 `deploy/`（MariaDB 健康检查 + `redis-init` 成功后启动 backend）。

### 9.2 配置与密钥清单

| 配置 | 用途 | 备注 |
|---|---|---|
| `SPRING_DATASOURCE_URL/USERNAME/PASSWORD`（部署 profile 使用 `DB_HOST/DB_PORT/DB_NAME/DB_USER/DB_PASSWORD`） | MariaDB 连接 | 部署配置通过 `application-docker.yml`/`application-lxc.yml` 映射；禁止硬编码真实凭据 |
| `SPRING_DATA_REDIS_HOST/PORT/PASSWORD/DATABASE`（部署 profile：`REDIS_*`） | Redis 连接 | 测试默认 DB 1；生产建议独立 DB/实例 |
| `DB_ROOT_PASSWORD`、`DB_PASSWORD`、`REDIS_PASSWORD` | Compose 初始化/服务口令 | 仅从 `.env` 注入，`.env` 不入库 |
| `JWT_SECRET`、`JWT_ISSUER` | Access Token 签名/签发者 | HS256 需 ≥32 字节随机密钥；禁止使用默认占位值 |
| `FILE_RECEIPT_SECRET`、`FILE_RECEIPT_ISSUER`、`FILE_RECEIPT_AUDIENCE` | 上传回执校验密钥/签发者/受众 | 密钥必须 ≥32 字符（`FileReceiptVerifier` 启动校验）；需与 upload-bff 一致；两个 compose 已透传（缺省回退开发占位值），**生产必须在 `.env` 替换为强随机值** |
| `AUTH_REFRESH_COOKIE_*` | Refresh Cookie 属性 | 见 §5.3；`Secure`/`SameSite` 需与 HTTPS/代理匹配 |
| `APP_CORS_ALLOWED_ORIGINS` | CORS 允许来源 | 逗号分隔；`*` 仅限非生产 |
| `APP_ADMIN_INIT_*` | 初始管理员 | 生产建议关闭或仅首次部署时开启并立即移除口令 |
| `FLYWAY_ENABLED` | Flyway 启动迁移开关（默认 `true`） | 仅排障/特殊迁移设为 `false`；关闭后不会自动升级 Schema |
| `APP_CACHE_SCHEDULER_*` / `APP_STATISTICS_SUMMARY_BACKFILL_ENABLED` | 缓存调度与回填开关 | 测试环境关闭调度；回填仅在四张汇总表全空时执行 |
| `AI_*`、`APP_SETTINGS_ENCRYPTION_KEY` | AI 草稿/复核/报告/作业评分配置，及界面保存 API Key 的加密主密钥 | 默认全部关闭；首次通过超管「AI 配置」保存前以 `AI_*` 为来源，保存后以 `ai_settings` 数据库单行为准；作业评分仍需只读挂载上传目录；变量见 `deploy/README.md#ai-评分辅助` |
| `IP2REGION_XDB_PATHS` | IP 离线库路径 | 默认同时加载 v4 + v6 classpath 资源 |

### 9.3 部署拓扑关键差异

- **docker-single**：`backend` 通过 `SPRING_PROFILES_ACTIVE=docker` + `/app/config/application-docker.yml` 加载配置；`SPRING_CONFIG_ADDITIONAL_LOCATION=/app/config/`；仅 `backend` 暴露端口（`BACKEND_PORT:8080`），MariaDB 默认仅映射宿主机回环 `127.0.0.1:13306:3306`（如需远程访问需显式改绑定并配置防火墙/VPN），Redis 不映射到宿主机。数据卷默认 `./data/mariadb`、`./data/redis`，可用 `MARIADB_DATA_DIR`、`REDIS_DATA_DIR` 覆盖。数据库首次初始化执行挂载的 `../shared/mariadb/01-schema.sql`，后端启动时 Flyway 记录基线 V1 并执行 V2 及后续迁移。`redis-init` 一次性初始化 `system:bootstrap:timestamp`，若设置 `APP_REDIS_USER_PASSWORD` 还会创建 ACL 用户（注：后端当前以 `REDIS_PASSWORD` 认证默认用户，`APP_REDIS_USER*` 仅作可选 ACL 预置，后端配置未消费）。
- **LXC 多 CT**：`CT-DB` 原生 MariaDB（导入 `ct-mariadb/01-schema.sql` 或空库交由 Flyway 初始化，并创建应用/迁移账号；见 LXC README 与迁移文档）；`CT-REDIS` 原生 Redis（使用 `ct-redis/redis.conf`，`appendonly yes` + RDB save + 可配置 `requirepass`，运行 `redis-init.sh`）；`CT-APP` 只跑 `backend` 容器，`.env` 中 `DB_HOST`/`REDIS_HOST` 指向 DB/Redis CT 的 IP，挂载 `application-lxc.yml`。生产不建议把 MariaDB 与 backend 合并在同一 CT（低流量场景除外）。
- **测试隔离**：`deploy/test/docker-compose.yml` 只绑定 `127.0.0.1`；测试 Redis 默认不启用 AOF/RDB 持久化（与生产 `redis.conf` 不同，见 `docs/operations/backup-restore.md`），测试数据可随时丢弃。

## 10. 修改指引（新功能/修复应改哪里）

| 变更类型 | 需要同步修改的位置 |
|---|---|
| 新增/修改 API | `controller`（绑定/校验/当前用户）→ `service/I*Service` + `impl` → `mapper`；DTO/VO 加校验；必要时 `SecurityConfig` 放行/角色规则；补充测试与 README/接口文档 |
| 修改权限/归属规则 | `SecurityConfig`、对应 Service 的归属校验、`TokenAuthenticationFilter`/`RedisToken`（如涉及令牌语义）；后端授权不得依赖前端路由 |
| 新增缓存键 | `RedisKeyUtil` 常量+TTL、`*CacheUtil`、所有写路径失效点、预热/纠偏逻辑；补充一致性测试；更新本文档 §6 |
| 修改事务/异步 | 事务在 Service 层；副作用放 `afterCommit`；避免事务内吞异常与同类自调用；补充回滚/故障注入测试；更新 §7 |
| 修改 Schema | 新增 Flyway `src/main/resources/db/migration/V{N}__*.sql`（已发布迁移不可改）；同步 `deploy/shared/mariadb/01-schema.sql` 与 LXC 副本（`diff` 一致）、备份/迁移文档、测试夹具与 ADR-0002；不得直接改生产库 |
| 修改部署变量/端口 | 同步更新 `deploy/docker-single/{docker-compose.yml,.env.example,backend/application-docker.yml,README.md}`、`deploy/lxc-multi-ct/**`、`deploy/README.md` 与 `README.md` |
| 新增文档 | 放到 `docs/` 对应主题目录；架构决策使用 `docs/adr/`；运维步骤放 `docs/operations/`；同步 `AGENTS.md` 的约束 |

## 11. 相关文档与跟踪

- 快速上手：`README.md`、`docs/project-logic-overview.md`
- 工程规范：`AGENTS.md`、`.github/PULL_REQUEST_TEMPLATE.md`
- 运维：`docs/operations/backup-restore.md`、`docs/operations/backup-restore-drill-2026-12-23.md`、`docs/operations/database-migration.md`、`deploy/README.md`、`deploy/docker-single/README.md`、`deploy/lxc-multi-ct/README.md`、`deploy/shared/README.md`、`deploy/shared/mariadb/README.md`、`deploy/lxc-multi-ct/ct-mariadb/README.md`
- 架构决策：`docs/adr/README.md`、`docs/adr/0001-auth-session-and-response-contract.md`、`docs/adr/0002-schema-authority-and-migrations.md`
- 历史设计与记录：`docs/architectural-plan*.md`、`docs/redis/`、`docs/refactor/`、`docs/bug-fix/`、`docs/monitoring/`、`docs/测试方案/`
- 跟踪 Issue：B01 #25（构建/测试基线）、B02 #27（事务原子性）、B03 #28（评分校验）、B04 #29（并发幂等）、B05 #30（RBAC/会话审计）、B07 #31（权威 Schema 与迁移）

## 12. Wave 3 新增文档索引

- 可观测性与部署诊断（G06-B #35）：[docs/operations/observability.md](./docs/operations/observability.md)
- 统计/异常标记/缓存一致性（B08 #32）：[docs/operations/statistics-consistency.md](./docs/operations/statistics-consistency.md)
- OpenAPI 契约（F07-B #33）：[docs/api/README.md](./docs/api/README.md)、快照 [docs/api/openapi.json](./docs/api/openapi.json)、更新脚本 `./scripts/export-openapi.sh`

## P0 新建标准与分档

`AiProviderClient` 供草稿、报告、复核和作业评分共用。能力判断和发送前都会检查授权的目标地址、模型、服务端密钥与开关。输出结构随系统提示传入，预算按实际请求体预留。JSON 模式只约束格式，草稿和报告分别执行本地内容校验。

`AiCapabilityController` 和 `AiRubricController` 负责读取能力、生成与调整。草稿服务限定 JSON 字段、纯文本、分类和指标数量、分档及目标总分。模型只接收当前输入，不能写入标准。`AiGenerationService` 通过独立的 `AiRunLedger` 短事务登记请求，按键去重，竞争预算和结算。入口提取当前用户 ID。前端优先使用异步接口，`AiRubricTasks` 在本机内存短暂保存结果，仅发起人可轮询。旧同步入口仍可用。任务自行核对已提交的角色和开关，外呼使用有界的 `AiProviderClient`，脱离数据库事务。等待数据库连接与每条账本 SQL 均受请求截止时间限制。草稿与作业评分首次至多输出 4096 token。若用量可信且发生截断，可在原截止时间内扩大到该业务上限。扩容与无效正文修复共享一次额外调用机会。用量结算与内容能否交付分开判断。进程中断后运行记录按两分钟租期收尾，结果不明的调用仍占预算。

草稿生成与调整失败时，`AiGenerationService` 将[诊断码](docs/operations/observability.md#rubric-audit)写入 `ai_generation_run.error_code`。诊断码只取本地定义的值或上游 HTTP 状态码。用量可信的截断未能恢复时返回 422 和 `AI_OUTPUT_TRUNCATED`。不保存上游响应正文、错误消息或推理内容。

标准创建和更新在事务内先校验目标树。更新按标准、分类、指标锁定读取，保留未提交的原分档，成功提交后才失效详情、列表和概览缓存。历史评分明细的外键保护仍然生效。接口见 [API 契约](docs/api/README.md)，配置见 [部署说明](deploy/README.md)。

### 作业 AI 评分参考

作业评分按任务登记、材料选取、评分校验和教师确认四步执行。目标是让大项目包里的报告和业务源码有机会共同进入评分依据，避免按压缩顺序拼接导致预算被仓库模板和构建配置占满。流程不执行学生代码，不递归解包，也不跨作业检索。

1. 提交事务完成后，`SubmissionGradeJobs` 按提交内容摘要（项目、提交次数、说明、文件路径、哈希、大小、原名和答辩材料）去重登记任务。`SubmissionGradeWorker` 领取租约后，向 `SubmissionContentExtractor` 传入本次评分标准，校验只读上传目录下的材料。
2. `SubmissionArchive` 先检查 ZIP 目录规模，按材料类别和代码扩展名轮流读取，过滤依赖、构建产物、常见配置、身份与自评信息。`SubmissionEvidence` 在本地将文本分为最多 480 字符的片段，按各项指标的中文双字词、英文与驼峰词命中数轮流选取。报告、源码、说明按 2∶2∶1 轮转，无候选的类别让出空间。相同片段去重，保留文件及片段序号。
3. `AiSubmissionGrader` 将节选作为不可信数据交给模型。ZIP 评分要求逐项标注已提供的来源或说明材料不足。服务端检查引用编号、JSON 结构、指标完整性、范围和精度，汇总总分并在判断说明前附上读取概况。完整但无效且用量已知的输出最多修复一次。
4. `SubmissionGradeLeases` 在领取、外呼前后和发布前核对权限、提交版本、租约版本和用量。发布只写 `scorer_type='ai', is_final=0` 的参考分。教师确认时复验项目归属，最终分由教师写入 `submission_record`，学生接口只返回最终成绩。失败保留错误码，教师仍可人工评分。配置、读取限额、升级和回退见 [AI 部署说明](deploy/README.md#作业-ai-评分参考)。

#### 作业材料处理方案与取舍

在单次提交的有限文本内检索即可复用当前客户端、账本和队列。自主 Agent 会增加模型调用次数与授权边界，本方案保留固定的调用次数上限。后续可根据教师复核时发现的漏选材料评估是否引入语义检索。

| 现成能力 | 本轮取舍 |
| --- | --- |
| [JDK ZipFile](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/zip/ZipFile.html)、[POI XWPF](https://poi.apache.org/apidocs/4.1/org/apache/poi/xwpf/usermodel/XWPFDocument.html)、PDFBox | 直接使用现有依赖，先看目录，再按需读流。Word 按正文次序读段落和表格。 |
| [Repomix](https://repomix.com/guide/configuration) | 借鉴源文件筛选与降噪。筛选规则由服务端控制，不启动 Node 或采用 ZIP 内的配置。 |
| [LangChain4j](https://docs.langchain4j.dev/tutorials/rag/) 与 [Spring AI](https://docs.spring.io/spring-ai/reference/rag/index.html) | 复用分块、检索、重排、合并的流程设计。单次提交的语料规模有界，直接复用现有模型客户端、用量账本和 JSON 校验。 |
| [Lucene BM25](https://lucene.apache.org/core/9_12_1/core/org/apache/lucene/search/similarities/BM25Similarity.html) | 作为相关性排序的参考。先用内存关键词检索，后续用教师标注意见衡量召回，再决定是否需要独立索引。 |

#### 材料覆盖验收

`SubmissionArchiveTest` 用 940 个文件的合成作业验证第 939 个文件的 Word 正文、表格与业务源码可同时选入。`SubmissionEvidenceTest` 验证长报告后段召回、跨语言片段轮转和去重。`AiSubmissionGradingIntegrationTest` 检查模型请求、未知编号拒收、教师可见的覆盖信息以及确认前学生不可见。

按提供的 6 个课程目标和 13 个指标构造评分标准，以升级前的 20,000 字符总上限单独检查项目 ZIP。从 940 个文件中提取 217 个，筛除 105 个，因读取上限跳过 613 个，无可用文本 5 个，解析失败 0 个。选入 14 个文件的 26 个片段，含 2 份报告类材料、4 份说明和 8 份源码。第 939 个文件的 Word 报告包含首段与后段命中，源码涵盖 Java、Vue、JavaScript 和 SQL。提交给评分器的项目正文及片段编号合计 12,000 字符。

抽检只构造请求，未外发真实作业，未计入真实答辩材料。片段中可找到团队协作、安全与接口等内容。对照 Word 正文及表格，“知识产权”只出现在最后的自评表中，已排除。正文虽有“总结”字样，所选片段未包含这个词。评分标准、文件内容或排列变化会影响命中结果，不能据此断定报告未讨论某项要求。

### 互评截止后复核

`PeerReviewFacts` 在独立只读事务内读取项目、名单、标准、交分主记录与明细，按账号去重，保留零分。来源指纹只用于校验。教师主动确认后，`PeerReviewService` 复用同步线程池、DeepSeek 客户端和 `AiRunLedger`，在独立的 REVIEW 额度桶中预留与结算。跨教师的请求在短事务内用 REVIEW 队列行串行检查，同一组的同一依据版本只允许一个运行中的请求。评分提交与复核共用 ScoringClock，按 APP_TIME_ZONE 判断截止时刻。调用前及交付前重新读取会话和事实，拒绝陈旧结果。模型只选事实键，展示文字由后端提供，未使用生成的自由文本。权限和状态见 [复核接口](docs/api/README.md#互评截止后的教师复核)。
