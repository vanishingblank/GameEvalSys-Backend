# AGENTS.md - GameEvalSys-Backend

本文件面向在本仓库工作的 Coding Agent 与开发者，是**修改约束与验证清单**的入口；系统结构与模块职责见 [ARCHITECTURE.md](./ARCHITECTURE.md)，部署与运维见 [README.md](./README.md)、[deploy/README.md](./deploy/README.md) 与 [docs/operations/backup-restore.md](./docs/operations/backup-restore.md)。

> 基线：2026-12-23，`master`。命令或配置变化时请同步更新本文件；与代码冲突时以代码与实测命令输出为准。

## 1. 硬性约束（先读）

### 1.1 环境与数据安全

- **禁止操作生产环境与真实数据**：不得连接生产数据库/Redis、不得执行生产部署、不得导出或提交真实用户数据、真实口令、Token、Cookie、`JWT_SECRET`、数据库备份文件。
- 本地开发/测试只使用**隔离环境**：`deploy/test/docker-compose.yml` 启动的 MariaDB（默认 `127.0.0.1:13306`，库 `gameeval_test`）与 Redis（默认 `127.0.0.1:16380`，DB 1），使用合成/脱敏种子（如 `src/test/resources/db/test-fixtures.sql`）。测试凭据仅为本地占位值，不得用于共享或生产环境。
- 文档、示例、`.env.example` 中的敏感值一律用占位符或环境变量引用；不要粘贴真实密钥。**不要提交 `.env`、备份 `.sql/.sql.gz`、dump、`data/` 目录**。
- 备份/恢复演练只在**新建的独立演练库/独立临时容器**上进行（如 `gameeval_backup_drill`），不得对共享测试库或任何生产库执行 `DROP DATABASE`、`TRUNCATE`、`FLUSHALL`、批量覆盖恢复等破坏性操作。演练后清理临时库/容器并保留命令与输出记录（见 `docs/operations/backup-restore.md`）。
- 禁止擅自执行 Schema 变更（DDL）：权威 Schema 与版本化迁移由 B07（#31）统一管理（见 [docs/adr/0002-schema-authority-and-migrations.md](./docs/adr/0002-schema-authority-and-migrations.md)）；不得直接修改生产库结构或手工修补汇总表数据。
- 权限/会话/日志安全以 [docs/security/rbac-matrix.md](./docs/security/rbac-matrix.md) 与 [ADR-0001](./docs/adr/0001-auth-session-and-response-contract.md) 为准：后端授权只由 Spring Security + Service 归属校验保证，前端路由/菜单仅用于展示；涉及认证、会话撤销、Cookie/CORS、代理信任、日志脱敏的改动必须同步审计矩阵与自动化测试。

### 1.2 Git 与共享工作树

- 除任务明确要求外，**不要 `git commit` / `git push` / 强制推送 / 改写历史**；改动留在工作树或任务指定分支，由协调者统一提交与合并。
- 多 Agent 共享同一工作树时，**禁止 `git checkout`、`git reset`、`git stash`、`git clean`** 等影响他人改动的操作；只修改任务写作用域内的文件，跨范围修改先与协调者确认。
- 提交前确认 `git diff` 只包含本任务范围；不要带入他人未完成的改动、构建产物（`target/`）、临时文件（`.drill-tmp/` 等）或凭据。

### 1.3 修改边界与兼容性

- 保持现有对外 API 路径、请求/响应结构与 `ResponseVO` 约定兼容；确需行为变更时先确认影响面，更新测试与文档，并在 PR 中说明风险与回滚方式。
- 错误契约：保持 HTTP 状态与业务 `code` 并存；并发写入冲突使用 `ResponseVO.conflict(...)` / `ScoringConflictException` 约定（HTTP 200 + `code=409` + `retryable`），不得破坏既有 400 校验结构、401/403/404 安全层响应与 500 错误结构（`retryable=false`）。
- 后端授权以 Spring Security + Service 归属校验为准；**前端动态路由/按钮权限不能作为后端授权依据**。
- 不修改无关模块、不顺手重构；不引入未经评估的新依赖（依赖变更需在 PR 中说明理由与风险；`pom.xml`/`application*.yml` 的并行修改需先与协调者对齐）。
- 不把未验证的猜测写成结论；不把待修复问题写成已修复。报告必须给出实际执行的命令与结果（日志/测试数/失败项）。

## 2. 项目概览

GameEvalSys Backend：评分平台后端，提供认证与会话、用户、项目、小组/评审组、打分标准、打分记录、提交、统计与导出、菜单动态路由、管理端监控等能力。前端仓库：<https://github.com/AleFlyX/GameEvalSys-Frontend>（独立仓库，不在本仓库修改）。

技术栈（`pom.xml` 实测）：

- Java 17、Spring Boot 3.2.12（G04-B 批 1a；3.2 线最后补丁，仍 EOL）、Maven Wrapper（`./mvnw`）
- Spring Security（JWT Access Token + Redis 会话 + Refresh Cookie，`STATELESS`）
- MyBatis 3.0.3 / MyBatis-Plus 3.5.5（**Mapper 全为注解 SQL，无 XML**）
- MariaDB 11.4（`mariadb-java-client`，HikariCP）；保留 `mysql-connector-j` 兼容依赖；Schema/Flyway 迁移使用 MariaDB 语法（未在 MySQL 8 验证）
- Redis 7（Lettuce，RESP2）：会话、刷新令牌、黑名单、缓存、在线用户索引、路由缓存
- JWT（jjwt 0.11.5，HMAC-SHA256）、BCrypt
- Apache POI 4.1.2（Excel 导出）、Hutool 5.8.22、ip2region 3.3.7（v4+v6 离线库）
- Lombok 1.18.36、Jackson 2.18.13（`jsr310`；覆盖 Boot 3.2.12 托管的 2.15.4）
- 依赖版本覆盖（G04-B 批 1a，2026-12-23）：Tomcat 10.1.63、MariaDB Connector/J 3.3.7、Netty 4.1.137.Final、Jackson 2.18.13；审计与后续桥接（Boot 3.5.16）/目标（Boot 4.2.1）批次见 [docs/dependencies/dependency-audit-2026-12-23.md](./docs/dependencies/dependency-audit-2026-12-23.md)
- 测试：JUnit 5 / Spring Boot Test；JaCoCo 0.8.11（`verify` 阶段行覆盖率门禁 **30%（0.30，`LINE COVEREDRATIO`）**；2026-12-23 最终 `clean verify`（280 tests、85 个被分析类；Lombok `@Generated` 生成方法由 JaCoCo 过滤）实测行覆盖 66.0%（4,830/7,316）、指令覆盖 68.5%（21,646/31,623）、分支 50.8%、方法 82.0%；2026-12-24 Issue #46 后 `clean verify` 285 tests，行覆盖 66.05%（4,833/7,317）、分支 50.82%、指令 68.46%；B01 基线行覆盖约 13% 时曾临时降至 10%；以 `pom.xml` 与 JaCoCo 报告为准）
- OpenAPI 契约（F07-B #33）：springdoc 2.5.0（`springdoc.version`；swagger-core-jakarta 2.2.21 / swagger-ui 5.13.0；`commons-lang3.version=3.18.0` 覆盖传递依赖 GHSA-j288-q9x7-2f5v）；`OpenApiConfig` + `docs/api/openapi.json` 快照 + `OpenApiContractTest`（`clean verify` 自动校验，更新用 `./scripts/export-openapi.sh`）；文档路径仅 `ROLE_super_admin`，`OPENAPI_ENABLED=false` 时 404

## 3. 目录与包结构

基础包：`com.eval.gameeval`（`src/main/java/com/eval/gameeval`）。

```text
GameEvalSys-Backend/
├─ AGENTS.md                 # 本文件：工程规范与 Agent 约束
├─ ARCHITECTURE.md           # 系统架构：模块职责/依赖/请求流/认证/缓存/事务/部署
├─ README.md                 # 快速开始、鉴权、测试、部署与文档索引
├─ pom.xml / mvnw / .mvn/    # Maven 构建与 Wrapper
├─ .github/
│  ├─ PULL_REQUEST_TEMPLATE.md
│  └─ workflows/ci.yml       # 后端 CI：JDK 17 + MariaDB 11.4 + Redis 7 + clean verify
├─ scripts/
│  └─ run-backend-tests.sh   # 容器化 Maven + 隔离测试库/Redis 运行测试
├─ deploy/
│  ├─ README.md              # 部署模板总览与事件运维
│  ├─ docker-single/         # 单机 Compose：backend + mariadb + redis + redis-init
│  ├─ lxc-multi-ct/          # LXC 多 CT：ct-backend（Compose）+ ct-mariadb + ct-redis
│  ├─ shared/                # 共享的 schema、Redis 配置与初始化脚本
│  └─ test/                  # 隔离测试依赖（Compose + init-test-db.sh）
├─ docs/
│  ├─ operations/            # 备份/恢复手册、演练记录、数据库迁移手册
│  ├─ security/              # RBAC 权限矩阵与会话安全审计（B05，rbac-matrix.md）
│  ├─ adr/                   # 架构决策记录（模板 + 已接受 ADR-0001/0002）
│  ├─ dependencies/          # 依赖审计与依赖树（dependency-audit-2026-12-23.md、dependency-tree.txt）
│  ├─ api/                   # OpenAPI 契约快照 openapi.json 与说明（F07-B）
│  └─ ...                    # 历史设计、重构、监控、测试方案
├─ src/main/java/com/eval/gameeval/
│  ├─ GameEvalApplication.java  # @SpringBootApplication + @EnableCaching/@EnableAsync/@EnableScheduling
│  ├─ aspect/                # @LogRecord + LogAspect + SensitiveDataMasker（脱敏）
│  ├─ config/                # SecurityConfig、CorsConfig、RedisConfig
│  ├─ controller/            # REST 控制器（14）
│  ├─ exception/             # GlobalExceptionHandler、BusinessException、ScoringConflictException
│  ├─ init/                  # AdminInitializer、ProjectStatisticsSummaryInitializer、CacheMaintenanceScheduler、OverviewWarmupService
│  ├─ interceptor/           # TokenAuthenticationFilter、NotFoundFilter、NotFoundExceptionAdvice、401/403 处理器
│  ├─ logging/               # 最近 WARN+ 日志环形缓冲（供监控接口读取）
│  ├─ mapper/                # 注解 SQL Mapper（15）
│  ├─ models/                # DTO/（按领域分组）、VO/、entity/（19）、enums/（UserRole、ProjectStatus）
│  ├─ security/              # JwtTokenService、AuthSessionStore、CurrentUserContext、ClientIpResolver、FileReceiptVerifier/Claims
│  ├─ service/               # 接口 + impl/（13 个实现）
│  └─ util/                  # RedisKeyUtil、RedisBaseUtil、RedisToken、TokenUtil、IpLocationService、*CacheUtil
├─ src/main/resources/       # application.yml、application.template.yml、logback-spring.xml、db/、ip2region/
├─ src/test/java/            # 单元测试 + integration/（依赖隔离 DB + Redis）
└─ src/test/resources/       # application-test.yml、db/（test/auth/scoring 合成夹具 + cleanup）
```

部署 profile 配置位于 `deploy/docker-single/backend/application-docker.yml` 与 `deploy/lxc-multi-ct/ct-backend/application-lxc.yml`（容器挂载到 `/app/config/`），不要与 `src/main/resources/application.yml` 混用。

## 4. 架构与编码约定

> 完整说明与依赖图见 [ARCHITECTURE.md](./ARCHITECTURE.md)；这里列出修改代码时必须遵守的约定。

### 4.1 分层与响应

- 请求入口：`RequestIdFilter`（`Ordered.HIGHEST_PRECEDENCE`，先于 Spring Security）解析请求头 `X-Request-Id`（合法 `^[A-Za-z0-9._-]{8,64}$` 沿用，否则生成 UUID），写入 MDC `requestId`、请求属性与响应头，结束时在 `finally` 中仅移除自身 MDC key；所有响应（成功/业务错误/400/401/403/404/500/CORS 拒绝与预检）均带 `X-Request-Id`，响应体结构不变；CORS `Access-Control-Expose-Headers` 暴露该头。详见 `docs/operations/observability.md` 与 `observability/` 测试。
- 调用链：`Controller → Service 接口 → ServiceImpl → Mapper → DB`；Controller 不直接访问 Mapper，不承载业务规则。
- 统一响应：`ResponseVO<T>`（`code/message/data`，并发冲突/500 可带可选 `retryable`），工厂方法 `success/error/badRequest/unauthorized/forbidden/notFound/conflict`。`code` 约定：200 成功、400 参数错误、401 未认证、403 无权限、404 不存在、409 并发冲突、500 服务错误。
- **HTTP 状态与业务 code 并存**：Service 层业务错误通过 `BusinessException`（400/401/403/404/409/500）或业务 `ResponseVO` 返回，通常为 HTTP 200 + body `code`；`ScoringConflictException` 为 **HTTP 200 + `code=409` + `retryable=true`**（评分提交幂等 upsert，可安全重试同一请求）；未预期异常/非唯一约束的数据库错误为 **HTTP 500 + `code=500` + `retryable=false`**；参数校验错误为 HTTP 400 + `ErrorDetailVO`（`VALIDATION_ERROR` 等）；未认证/无权限分别为 HTTP 401/403；未认证未知路由 404、已认证未知路由 404（`NotFoundExceptionAdvice` 统一 `ResponseVO`）；未认证访问 `/actuator/**` 按受保护路由返回 401。新增接口必须保持该约定，调用方需同时判断 HTTP 状态与 `code`，并发写入场景遵循 `409 + retryable` 契约（详见 `docs/security/rbac-matrix.md` §2.2 与 `ScoringRecordController` 注释）。
- 控制器使用 `@Valid` 校验 DTO；`GlobalExceptionHandler` 统一处理 `BusinessException`、校验/绑定/类型/缺参/JSON 解析错误、并发冲突（`ConcurrencyFailureException`/`QueryTimeoutException`/`DuplicateKeyException` → 409 retryable=true）、数据访问/未预期异常（500 retryable=false）。
- 业务查询/写入的当前用户 ID 一律通过 `CurrentUserContext.getCurrentUserId()` 获取，不信任请求体/查询参数中的 `userId`；`SubmissionController` 的回调接口会强制覆盖 `userId` 为当前登录用户。

### 4.2 事务与异步重算

- 多表写操作在 Service 实现上使用 `@Transactional(rollbackFor = Exception.class)`；事务内**不得捕获异常后正常返回**（会阻止回滚）。需要返回业务错误时抛出 `BusinessException`（由 `GlobalExceptionHandler` 转统一 `ResponseVO`，异常传播触发回滚），或把判断放到事务外层；不要用 `try/catch` 吞掉异常后返回错误 `ResponseVO`。
- 所有参数/归属/状态/集合/范围校验必须在任何写库操作之前完成，保证非法请求“零数据库变更”。评分提交（B03）：`ScoringRecordServiceImpl` 常量 `REQUIRE_ALL_STANDARD_INDICATORS=true`（必须包含评分标准全部指标，缺项/重复/越界/非本项目标准指标均拒绝）、`SCORE_MAX_SCALE=2`（`stripTrailingZeros()` 后小数位 >2 拒绝，如 `1.230` 允许、`1.234` 拒绝）、`SCORE_DECIMAL_LIMIT=99999999.99`；明细与总分统一服务端 `BigDecimal` 计算/汇总（`RoundingMode.UNNECESSARY`，不用 `double`）。
- 并发控制（B04）：`ScoringRecordServiceImpl.submitScore` 先 `lockProjectGroupForUpdate(projectId, groupId)` 锁 `project_group` 关联行串行化同一项目-小组写入，再用 `selectByUniqueKeyForUpdate` 锁定读最新主记录；首次插入命中 `uk_project_group_user` 的 `DuplicateKeyException` 时自动转为更新既有记录；仍无法处理/行锁或唯一冲突重试失败抛 `ScoringConflictException`（HTTP 200 + `code=409` + `retryable=true`），事务完整回滚、无部分写入。不同用户/不同小组互不覆盖（唯一键 `(project_id, group_info_id, user_id)` + 行锁）。
- 事务提交后的副作用（异步重算、缓存清理）使用 `TransactionSynchronizationManager.registerSynchronization(...afterCommit...)`；评分提交的缓存失效（用户项目打分页/概览/项目统计）与统计汇总重建、恶意标记重算均注册在 `afterCommit`（提交失败/回滚不执行）；`ProjectServiceImpl` 的恶意标记重算同样在提交后触发。不要在事务提交前触发异步重算或清理缓存。
- 注意自调用：`@Transactional`/`@Async` 依赖 Spring 代理，同类内部直接调用不会重新开启事务/异步；需要时拆到独立 Bean 或依赖外层事务。
- `@Async` 重算（`ProjectMaliciousRebuildTaskService`、`ProjectStatisticsSummaryRebuildService`）不是持久任务队列，任务状态仅存 Redis 且会过期；不要假设进程重启后任务自动恢复。
- 新增/修改评分等事务路径必须补充故障注入（事务内异常回滚、零部分写入）、并发（首次提交/更新竞争、唯一键冲突、不同用户互不覆盖）、精度/完整性校验与 `409/retryable` 契约测试（参考 `src/test/java/com/eval/gameeval/scoring/` 与 `integration/scoring/`、`ScoringRecordTransactionIntegrationTest`、`ScoringRecordConcurrencyIntegrationTest`、`ScoringRecordValidationIntegrationTest`）。

### 4.3 缓存

- 缓存键与 TTL 统一定义在 `util/RedisKeyUtil.java`；会话/令牌/在线索引键在 `security/AuthSessionStore.java`（`auth:*`）；新增键必须同时定义 TTL 并更新失效、预热与文档。
- 缓存通过 `*CacheUtil` + `RedisBaseUtil` 显式读写（Cache-Aside）；当前未使用 `@Cacheable` 注解。写路径必须清理受影响缓存（列表/详情/统计/概览/用户授权/评分页），注意跨用户影响。
- 空值缓存（`:null`，300s）用于防止穿透；缓存实现要容忍 Redis 异常（`RedisBaseUtil` 已捕获并降级），但不能把 Redis 当作业务数据唯一来源。
- 会话与 token 校验依赖 Redis；Redis 不可用/被清空会导致登录态失效（用户需重新登录），这是可接受的运行态降级；MariaDB 是业务数据唯一权威来源。
- 路由缓存按 `role + auth:menu:version` 隔离；菜单变更必须递增版本号（`MenuRouteCacheUtil.bumpMenuRoutesVersion`）。
- 缓存键/TTL/失效逻辑变化必须同步更新 `ARCHITECTURE.md` §6 与相关测试。

### 4.4 鉴权与会话

- **完整 RBAC 矩阵与会话安全审计见 [docs/security/rbac-matrix.md](./docs/security/rbac-matrix.md)**（B05 #30 交付；含接口矩阵、状态码、Cookie/CORS/代理边界、已修复 F1–F14、接受风险 §10、未验证 §11）。本节为修改时必须遵守的摘要，冲突时以最新源码与 rbac-matrix 为准。
- `SecurityConfig`（B05 收紧后，按匹配顺序）：放行 `POST /auth/login`、`/auth/logout`、`/auth/refresh`；`/actuator/**`、`/admin/monitor/**`、`/admin/menus/**` 仅 `ROLE_super_admin`；`/admin/sessions/**`、`/admin/online-users/**`、`/admin/users/**`、`/admin/**`、`/users/**`（`PUT /users/me/password` 例外，所有已认证角色可改自己密码）、`/groups/**`、`/reviewer-groups/**`、`/statistics/**`、`GET /projects`、`GET /projects/overview`、`POST /projects`、`PUT /projects/**`、`POST /projects/*/end`、`/projects/*/statistics/**`、`/projects/*/export/**`、`GET /scoring-standards/overview`、`POST /scoring-standards`、`PUT /scoring-standards/**` 需 `ROLE_admin`/`ROLE_super_admin`；其余 `authenticated()`。新增接口默认需要认证；调整放行/角色规则必须评估影响、补充四角色矩阵测试并同步 rbac-matrix。
- 角色：`super_admin`、`admin`、`scorer`、`normal`；Spring Security authority 为 `ROLE_<role>`。资源归属/项目权限必须在 Service 内校验：`GET /projects/{id}` 由 `ProjectServiceImpl.getProjectDetail` 校验（管理员或已分配 `project_scorer`，非管理员对不存在项目同样 403）；评分用户必须属于 `project_scorer` 且只能读写自己的评分记录；学生只能读/操作自己的提交记录（跨用户 404）；`admin` **不可创建/修改/设为/删除 `super_admin`**，不可删除其他 admin，不可踢 `super_admin` 会话（`AuthServiceImpl.kickSession/kickAllSessions`，业务 403）。
- **Access Token 校验（每请求）**：JWT Bearer（HS256）→ Redis 会话/黑名单/tokenVersion/`sub` 一致性 → **`TokenAuthenticationFilter` 再按 `userId` 查询 DB `sys_user`**，用户不存在/停用/已删除不建立认证，角色以 DB `role` 为准（不信任 JWT 旧 `role`）。因此 DB 直接停用/删除/改角色即时生效；DB 异常时不认证并继续链（最终 401）。
- 查询参数令牌仅精确路径 `/admin/monitor/stream` 可用（`?accessToken=`；带 `Authorization` 头时优先头）；其他路径忽略查询参数令牌。
- **Refresh Token 仅通过 HttpOnly Cookie + body `sid` 使用**；`auth.refresh-cookie.path` 默认 `/api/v1/auth/refresh`，与反向代理前缀一致（直连根路径部署需设 `/auth/refresh`）。刷新（B05）：校验 refresh 哈希 → 校验 DB 用户存在/启用/未删除 → 以 DB 角色签发 → 校验会话 `tokenVersion == 当前版本` → 轮换 refresh（覆盖摘要）并**拉黑旧 access `jti`**（旧 access 立即失效）；旧 refresh 重放/不匹配/会话 tokenVersion 不一致时撤销该会话并清理在线索引。严格单次刷新（无宽限期）：多标签并发刷新需前端串行化（`refreshPromise`），否则可能触发重登（rbac-matrix §10 接受风险）。
- 撤销会话：登出/踢单会话/踢全部使用 `AuthSessionStore` 删除会话/refresh、拉黑 `jti`、重建在线索引；`kickAllSessions` 逐个会话拉黑并清理（仅管理员；不可踢 `super_admin`）；禁用/删除/改密/角色变更等使用 `bumpTokenVersion` + `clearUserSessions`（旧 access/refresh 均失效）。登出/刷新失败/登录失败不泄露账号是否存在（统一提示）。修改令牌语义时同步检查 `JwtTokenService`、`RedisToken`、`AuthSessionStore`、`AuthServiceImpl`、`UserServiceImpl`、`TokenAuthenticationFilter` 及 rbac-matrix 测试。
- 日志与响应脱敏：`AuthController` 的登录/刷新/登出已移除 `@LogRecord`；`LogAspect` 对 `@LogRecord` 参数/返回值统一经 `SensitiveDataMasker` 脱敏（password/token/authorization/cookie/Set-Cookie/secret 等，含嵌套/集合/`ResponseEntity` 头与字符串回退）；仍**不要**在日志/响应输出密码、Token、Cookie、密钥，不要给含敏感入参/出参的方法新增 `@LogRecord`。
- **代理信任边界**：客户端 IP 统一用 `ClientIpResolver`（`AuthController.buildLoginMeta` 等）；`app.security.trusted-proxies`（env `APP_SECURITY_TRUSTED_PROXIES`，默认 `127.0.0.0/8,::1/128,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16` 回环+私网，适配 Docker/LXC nginx）；仅 `remoteAddr` 属于可信代理时才读 `X-Forwarded-For`/`X-Real-IP`，XFF 从右向左跳过可信代理取第一个非可信地址；不可信来源直接使用 `remoteAddr`。若后端可能被不可信内网客户端直达，收窄为仅反代地址（compose 已透传 `APP_SECURITY_TRUSTED_PROXIES`，同时应在 profile yml/.env 设置）。
- **CORS/CSRF**：`SecurityConfig` 已启用 `.cors(withDefaults())` 复用 `CorsConfig`（`APP_CORS_ALLOWED_ORIGINS`，默认本地白名单）；预检在鉴权前处理（允许来源 200/不允许 403）；`app.cors.allowed-origins=*` 会退化为反射任意来源+凭据，**生产禁止 `*`**；CSRF 关闭依赖 Bearer + HttpOnly Refresh Cookie + CORS 白名单 + SameSite/Secure，残余风险见 rbac-matrix §6.3。
- 代理/部署注意：仅 SSE `/admin/monitor/stream` 允许 `?accessToken=`（URL 可能进入 nginx/代理访问日志，建议日志脱敏/禁用查询串记录；长期可评估一次性 SSE ticket）；`/actuator/health` 返回原生 `{"status":"UP"}` 且需 `super_admin`；非 health Actuator 端点默认未暴露，生产如需暴露须同时评估安全规则。
- 已知未修/接受风险（不要写成已修复）：`endProject` 只把 `status` 改 `ended` 未改 `end_date`，随后 `reconcileProjectStatuses` 可能按未来 `end_date` 回写 `ongoing`；登录/刷新无限流；CORS `*` 配置风险；SSE 查询参数令牌；严格单次 refresh 的并发重登；`admin` 可查看/踢其他 admin 会话、可重置非 `super_admin` 密码；服务层直调残留（`ReviewerGroupServiceImpl`/`MenuServiceImpl`/`GroupServiceImpl` 旧角色判断）；`submissions` 未限制仅 `normal` 提交；JWT/`FILE_RECEIPT_SECRET` 默认占位密钥必须部署覆盖。完整清单与理由见 rbac-matrix §10–§11。

### 4.5 数据访问与 Schema

- Mapper 仅使用注解 SQL（`@Select/@Insert/@Update/@Delete`）或 MyBatis-Plus `BaseMapper`，不新增 XML；动态 SQL 用 `<script>`。
- Entity 使用 `@TableName`、`@Data`、`@Accessors(chain = true)`；字段下划线↔驼峰由 MyBatis-Plus 处理；主键自增。
- 软删除：`is_deleted`（`sys_user` 另有 `delete_token` + `uk_username_token`，删除时 `delete_token` 置为记录 ID 以支持同名重建）。查询必须显式/一致地过滤已删除记录（MyBatis-Plus 全局逻辑删除字段为 `is_deleted`）。
- 时间字段使用 `LocalDateTime`、`Asia/Shanghai` 应用时区；统计金额/分数使用 `BigDecimal`，不要用 `double` 做金额/总分累加。
- Schema 权威来源与迁移：以 `deploy/shared/mariadb/01-schema.sql` 为全新安装权威 schema（`deploy/lxc-multi-ct/ct-mariadb/01-schema.sql` 为同步副本，必须保持 `diff` 一致）；版本化迁移使用 Flyway 11.8.2（`src/main/resources/db/migration/V{N}__*.sql`；`V1__baseline_schema.sql` 基线、`V2__upgrade_from_legacy_deploy_schema.sql` 旧部署升级；`spring.flyway.enabled=${FLYWAY_ENABLED:true}`、`baseline-on-migrate=true`、`baseline-version=1`、`clean-disabled=true`）。新增结构变更必须新增 `V{N}__*.sql`（已发布迁移不可改），同步权威 schema 与 LXC 副本、测试夹具、备份/迁移文档；`FLYWAY_ENABLED=false` 仅限排障/特殊迁移，正常发布不得关闭。历史脚本 `src/main/resources/db/sql.sql`、`testSql.sql`、`sqlScheduler*.sql`、`db/devDataTransfer/*.sql` 已废弃/归档，不得再作为初始化或迁移依据。**禁止直接改生产库或手工修补汇总表**；升级/失败恢复与账号权限见 `docs/operations/database-migration.md` 与 `docs/adr/0002-schema-authority-and-migrations.md`。schema 同步改动后运行 `./deploy/shared/mariadb/check-schema-sync.sh`（shared == LXC 副本、`01-schema.sql` 主体 == V1、V1 不含 `CREATE DATABASE/USE`）；应用启动后库内共 21 张表（20 业务表 + `flyway_schema_history`）。
- 项目状态由时间驱动：数据库事件 `update_project_status` + 调度纠偏；Docker 部署通过 `--event-scheduler=ON` 开启调度器，LXC 原生 MariaDB 需在服务配置中开启。

### 4.6 日志与可观测性

- 使用 SLF4J（`@Slf4j`）；错误日志带上下文（ID/状态），但不得包含敏感信息。
- 操作日志使用 `@LogRecord(value, module)`（`LogAspect` 记录参数/耗时/返回值/异常）；`LogAspect` 统一调用 `SensitiveDataMasker` 对参数与返回值脱敏（密码/Token/Cookie/Authorization/secret/Set-Cookie 等字段，含嵌套对象/集合/`ResponseEntity` 头与字符串回退）。`AuthController` 的 login/refresh/logout 不使用 `@LogRecord`；不要滥用于高频读接口，也不要给含敏感入参/出参的方法新增 `@LogRecord`。
- 最近 WARN+ 日志保存在内存环形缓冲（最多 5 条），仅用于 `/admin/monitor/logs` 诊断，重启即失；不是审计日志。
- 监控接口在 `/admin/monitor/**`（仅 `super_admin`）；SSE 仅精确路径 `/admin/monitor/stream` 支持 `accessToken` 查询参数回退（带 Authorization 头优先），其他接口禁用查询参数令牌。生产注意代理访问日志对查询串的暴露（见 rbac-matrix §10.4）。
- 请求 ID：`logback-spring.xml` 的 console pattern 含 `[%X{requestId:-}]`（`application.yml` 的 `logging.pattern.console` 被其覆盖）；`@Async` 重算、调度任务、SSE 推送线程不继承 MDC；`/admin/monitor/logs` 内存缓冲不含 requestId、重启即失；无跨服务 traceId、无文件 appender。详见 `docs/operations/observability.md`。
- 故障诊断现状：`/admin/monitor/health` 返回 `overallStatus`（UP/DEGRADED/DOWN）+ `datasourceStatus`/`redisStatus` + 摘要；`/datasource`、`/redis` 提供状态、错误摘要（≤120 字符）、脱敏配置与连接池/Ping；`/actuator/health` 原生 `{"status":"UP"}`（不展开组件）；均仅 `super_admin`。DB/Redis `DOWN`/`DEGRADED` 分支未做故障注入实测；Schema 版本经 `flyway_schema_history`/启动日志确认，未结构化为监控字段。
- 测试环境 MyBatis SQL 日志走 stdout（`application-test.yml` 的 `StdOutImpl`），不是生产配置；生产请保持 `com.eval.gameeval` 非 DEBUG 或确认 SQL 参数日志不落盘（见 rbac-matrix §7.2）。

## 5. 构建、运行与测试

### 5.1 环境要求

- JDK 17（编译目标 17）与 Maven 3.9+（推荐直接使用仓库 `./mvnw`）；或使用 Docker 容器化 Maven（`maven:3.9-eclipse-temurin-17`），**不要求宿主机安装 JDK/Maven**。
- MariaDB 11.4 与 Redis 7（本地/CI 用容器提供）。
- 运行测试前确保隔离依赖已启动：`docker compose -f deploy/test/docker-compose.yml up -d --wait`。

### 5.2 命令（以仓库脚本与 CI 为准）

```bash
# 使用隔离环境运行测试（推荐；自动启动/复用 deploy/test 的 MariaDB:13306 + Redis:16380）
# 说明：测试启动时会执行 Flyway（baseline V1 + 幂等 V2），验证迁移链路；仅在排障时临时使用 FLYWAY_ENABLED=false
# 2026-12-23 最终实测（Wave 3 合入后）：clean verify → Tests run: 280, Failures: 0, Errors: 0, Skipped: 0；BUILD SUCCESS
./scripts/run-backend-tests.sh test
./scripts/run-backend-tests.sh clean verify
./scripts/run-backend-tests.sh test -Dtest=ScoringStandardIntegrationTest

# 宿主机已有 JDK 17 + Maven，且隔离依赖已启动时，可直接指定环境变量运行
SPRING_DATASOURCE_URL='jdbc:mariadb://127.0.0.1:13306/gameeval_test?useUnicode=true&characterEncoding=utf8&allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Shanghai' \
SPRING_DATASOURCE_USERNAME=root SPRING_DATASOURCE_PASSWORD='<local-test-root-password>' \
SPRING_DATA_REDIS_HOST=127.0.0.1 SPRING_DATA_REDIS_PORT=16380 SPRING_DATA_REDIS_PASSWORD='<local-test-redis-password>' SPRING_DATA_REDIS_DATABASE=1 \
APP_ADMIN_INIT_ENABLED=false APP_CACHE_SCHEDULER_ENABLED=false \
./mvnw -B -ntp clean verify

# 本地开发运行（需先准备本地 MariaDB/Redis 并初始化 schema；默认连接 127.0.0.1:3306/gameeval 与 127.0.0.1:6379，可用环境变量覆盖）
./mvnw spring-boot:run

# 构建 jar（跳过测试）
./mvnw -B clean package -DskipTests
```

`scripts/run-backend-tests.sh` 默认使用端口 `13306`/`16380`、库 `gameeval_test`、Redis DB 1、`APP_ADMIN_INIT_ENABLED=false`、`APP_CACHE_SCHEDULER_ENABLED=false`，并挂载 `gameeval-m2` 缓存；可用 `MARIADB_TEST_PORT`、`REDIS_TEST_PORT`、`TEST_DB_NAME`、`MAVEN_IMAGE`、`MARIADB_ROOT_PASSWORD`、`REDIS_TEST_PASSWORD` 覆盖。CI（`.github/workflows/ci.yml`）使用服务容器（MariaDB 11.4 + Redis 7）：先运行 `./deploy/shared/mariadb/check-schema-sync.sh` 校验 shared/LXC/V1 同步，再由 `deploy/test/init-test-db.sh` 用权威 schema 初始化 `gameeval_test`，然后执行 `./mvnw -B -ntp clean verify` 并上传 surefire/JaCoCo 报告。

**2026-12-23 最终验证（主工作树，Wave 3 合入后）**：
- 隔离 `clean verify` → **Tests run: 280, Failures: 0, Errors: 0, Skipped: 0；All coverage checks have been met；BUILD SUCCESS**（演进：基线 57 → B02–B05 189 → Wave 3 280；Wave 3 新增：G06-B 39、F07-B 6、B08 46；日志 `.work/backend-verify-w3-final.log`）。
- 2026-12-24 Issue #46（`fix/backend-b08-summary-lock`）验证：隔离 `clean verify` → **Tests run: 285, Failures: 0, Errors: 0, Skipped: 0；All coverage checks have been met；BUILD SUCCESS**（行覆盖 66.05% = 4,833/7,317，分支 50.82%，指令 68.46%；新增 `ProjectStatisticsSummaryRebuildContractTest` 3 项与 `AsyncRebuildConsistencyIntegrationTest` 2 项；日志 `/root/gameeval-sys/.work/pr-logs/followup-be-b08-verify.log`）。
- 新装路径：以权威 schema 重置 `gameeval_test`（21 张表，Flyway `1 BASELINE` + `2 SQL`）后 `clean verify` 全过（189 tests 时复验；Wave 3 在同一新装库上全量通过）；后续上下文 Flyway 显示 `up to date`。
- 依赖批 1a 后发现：`w3-stats` 修复了两处统计口径缺陷（`tinyint(1)`→Boolean 解析与恶意重算未刷新摘要），并新增 46 项统计/缓存一致性测试；`w3-obs` 新增 39 项请求 ID/可观测性测试；`w3-openapi` 新增 6 项契约测试。
- 测试分组命令（需隔离库/Redis）：`-Dtest='AuthRbacMatrixIntegrationTest,AuthSessionRotationIntegrationTest,AuthCorsProxyAndLoggingIntegrationTest,ClientIpResolverTest,TokenAuthenticationFilterTest,SensitiveLogMaskingTest'` 等；评分测试位于 `scoring/` 与 `integration/scoring/`。

### 5.3 测试约束

- 单元测试位于 `src/test/java/com/eval/gameeval/service/`、`util/`、`security/`、`scoring/`、`auth/` 等；集成测试位于 `src/test/java/com/eval/gameeval/integration/`（含 `auth/`、`scoring/` 子包），需要真实隔离 MariaDB + Redis；测试 profile 为 `src/test/resources/application-test.yml`。
- 测试只允许连接**隔离测试库/Redis**（默认 `gameeval_test` + Redis DB 1；B05 审计测试使用独立库/Redis DB，如 `gameeval_test_auth` + Redis DB 3，均通过环境变量配置，默认值仅用于本地隔离容器）；禁止把测试环境变量指向共享/生产库；测试结束后不得在共享测试库遗留不可清理的数据（使用夹具/事务回滚/唯一前缀并在测试中清理）。
- 集成测试种子：`src/test/resources/db/test-fixtures.sql`（B01 固定用户 ID 1=super_admin、2=admin、3=scorer、4=normal；`INSERT IGNORE` 幂等，合成数据），`auth-fixtures.sql`（B05 角色矩阵/会话测试，用户 9005/9006、项目 9001/9002 等）、`scoring-fixtures.sql` + `scoring-fixtures-cleanup.sql`（B02–B04 评分测试）；不要在测试代码中硬编码真实凭据。`SystemMonitorIntegrationTest` 现读取 `spring.data.redis.database`（不再硬编码 DB 1）。
- 新增/修复业务逻辑必须配套测试：事务/回滚用故障注入或 mock 抛异常验证；并发用真实库唯一约束或并发测试验证；权限/越权用四角色矩阵与资源归属用例验证；缓存一致性验证命中/失效/空值/降级；序列化改动验证 Redis 读写往返。
- 覆盖率门禁：`verify` 阶段 JaCoCo 行覆盖率（`LINE COVEREDRATIO`）**当前门禁 30%（0.30）**；2026-12-23 最终 `clean verify`（280 tests，85 个被分析类；Lombok `@Generated` 生成方法由 JaCoCo 过滤）实测**行覆盖 66.0%（4,830/7,316）、指令覆盖 68.5%（21,646/31,623）、分支 50.8%、方法 82.0%**；B01 基线行覆盖约 13% 时曾临时降至 10% 以解除阻塞。新增/修复代码必须附带测试，不得显著拉低行覆盖；调整门禁/覆盖率口径需在 CI/PR 中说明并以 `pom.xml` 与 JaCoCo 报告为准。
- 测试失败时不得通过跳过/删除断言“变绿”；先定位是否为种子缺失、隔离配置或真实缺陷。不伪造测试输出；报告中给出实际命令、通过/失败数与失败原因。
- 统计/一致性测试：`statistics/`（23 单元/契约，含 Issue #46 新增 `ProjectStatisticsSummaryRebuildContractTest`）与 `integration/statistics/`（28 集成，ID 段 9300+，`statistics-fixtures*.sql` 清理）覆盖摘要/缓存/恶意规则/异步任务/故障注入与项目级串行化；测试不得依赖固定睡眠（使用有界轮询）；同项目摘要重建已通过项目行锁串行化（Issue #46 D4），并发重建测试要求 0 死锁牺牲者（`B08-ASYNC-03/04/05`），仍未修限制见 `docs/operations/statistics-consistency.md` §6.2。
- 修改 `scripts/run-backend-tests.sh`、`deploy/test/`、`.github/workflows/ci.yml`、`pom.xml` 或测试配置属于基础设施变更，需与协调者对齐并附验证证据。

## 6. 文档与变更同步

| 变更内容 | 必须同步的文档/产物 |
|---|---|
| 新增/修改 API 或响应结构 | `README.md`（核心能力/鉴权如涉及）、`ARCHITECTURE.md`（§2/§4）、相关测试；API 契约快照 `docs/api/openapi.json`（`./scripts/export-openapi.sh` 更新并评审差异；`OpenApiContractTest` 在 `clean verify` 校验）；必要时 `postman/` 或 `docs/api-call.md`（历史文档，标注最新接口以代码/OpenAPI 为准） |
| 架构/依赖/事务/缓存/异步策略变化 | `ARCHITECTURE.md`；重要且难以回退的决策新增 ADR（`docs/adr/`，复制 `template.md`，不得修改已接受 ADR 的结论，只能新增 Superseded 记录） |
| 权限/会话/Cookie/CORS/代理信任/日志脱敏/错误契约变化 | `docs/security/rbac-matrix.md`（接口矩阵、状态码、接受风险/未验证）、`docs/adr/0001-auth-session-and-response-contract.md`、`ARCHITECTURE.md` §4/§5、`README.md` 鉴权说明、`AGENTS.md` §4.4/§4.6 与相关测试 |
| 测试数/覆盖率门禁/CI 流程变化 | `AGENTS.md` §2/§5、`README.md` 测试章节、`.github/PULL_REQUEST_TEMPLATE.md`、`pom.xml`/CI 注释与实测记录 |
| Schema/迁移变化 | `docs/adr/0002-schema-authority-and-migrations.md`（B07 结论）、`deploy/shared/mariadb/01-schema.sql`、`deploy/lxc-multi-ct/ct-mariadb/01-schema.sql`、`docs/operations/backup-restore.md`、测试夹具 |
| 部署变量/端口/健康检查/备份流程变化 | `deploy/README.md`、`deploy/docker-single/README.md`、`deploy/lxc-multi-ct/README.md`、`deploy/shared/README.md`、`deploy/docker-single/{docker-compose.yml,.env.example}`、`deploy/lxc-multi-ct/ct-backend/{docker-compose.yml,.env.example}`、`README.md`、`docs/operations/backup-restore.md` |
| Flyway/Schema 初始化或迁移流程变化 | `docs/operations/database-migration.md`、`deploy/shared/mariadb/README.md`、`deploy/lxc-multi-ct/ct-mariadb/README.md`、`docs/adr/0002-schema-authority-and-migrations.md`、`deploy/**/README.md`、`README.md`（测试/初始化章节） |
| 工程规范/测试命令变化 | `AGENTS.md`（本文件）、`README.md`（测试章节以实测命令为准）、`.github/PULL_REQUEST_TEMPLATE.md`（如检查项变化） |
| 可观测性/请求 ID/日志/CORS 头变化 | `docs/operations/observability.md`、`ARCHITECTURE.md` §4.1/§4.6、`logback-spring.xml`、`observability/` 测试 |
| 统计/异常标记/缓存一致性变化 | `docs/operations/statistics-consistency.md`、`ARCHITECTURE.md` §4.2/§6、`statistics/` 测试与 `statistics-fixtures*.sql` |
| API 契约/OpenAPI/springdoc 变化 | `docs/api/openapi.json`（`./scripts/export-openapi.sh`）、`docs/api/README.md`、`OpenApiConfig`/`SecurityConfig` OpenAPI 规则与 `openapi/` 测试 |
| 已知问题/风险/回滚方案 | PR 描述（使用 `.github/PULL_REQUEST_TEMPLATE.md`）；必要时写入 `docs/operations/` 或在 Issue 跟踪 |

- 文档必须引用**真实存在的目录/类/命令/配置项**；先读源码再写，不得编造类名、接口或参数。
- 不提交真实凭据/生产数据；示例密码/Token 用占位符。
- ADR 流程：复制 `docs/adr/template.md` → 命名 `NNNN-kebab-title.md` → 填写背景/决策/备选/后果/验证 → 在 `docs/adr/README.md` 索引中登记 → PR 关联 Issue。

## 7. 部署注意事项

- 部署资产在 `deploy/`，不修改 `src/main/resources` 中的开发默认配置；部署 profile 为 `docker` / `lxc`。
- 单机 Docker：`deploy/docker-single/`（`docker compose --env-file .env up -d --build`；MariaDB 默认仅绑定 `127.0.0.1:13306`）；LXC 多 CT：`deploy/lxc-multi-ct/`（`CT-DB` + `CT-REDIS` + `CT-APP`）；详见各自 README 与 `deploy/README.md`。修改 `.env` 后用 `docker compose up -d` 重建容器（`restart` 不应用新环境变量）。
- 凭据仅通过 `.env`/环境变量注入；`.env.example` 中 `*_PASSWORD`、`JWT_SECRET`、`APP_ADMIN_INIT_*` 必须替换为强随机值/BCrypt 哈希；`FILE_RECEIPT_SECRET` 需 ≥32 字符并与上传 BFF 一致（两个 compose 已透传 `FILE_RECEIPT_*`，缺省会回退到开发占位值，生产必须在 `.env` 替换）。生产建议关闭 `APP_ADMIN_INIT_ENABLED` 或仅在首次初始化时开启。
- OpenAPI 文档开关（F07-B）：`OPENAPI_ENABLED`（默认 `true`，仅 `ROLE_super_admin` 可访问 `/v3/api-docs`、`/swagger-ui/**`；设为 `false` 时均 404）。两个 compose 与 `.env.example` 已透传；生产不需要在线文档时设为 `false`。契约快照 `docs/api/openapi.json` 必须与代码同步（`./scripts/export-openapi.sh`），`OpenApiContractTest` 在 `clean verify` 校验。
- 代理信任边界（B05）：两个 compose 已透传 `APP_SECURITY_TRUSTED_PROXIES`（默认 `127.0.0.0/8,::1/128,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16`，回环+私网，适配 Docker/LXC nginx）；`app.security.trusted-proxies` 在 `application.yml` 显式声明，仅当直连对端属于可信代理时才读取 `X-Forwarded-For`/`X-Real-IP`。若后端可能被不可信内网客户端直达，在 `.env` 中收窄为反代地址/网段。
- 安全配置基线（B05，详见 `docs/security/rbac-matrix.md`）：`APP_CORS_ALLOWED_ORIGINS` 生产必须为实际前端来源、禁止 `*`；refresh 严格单次轮换，前端需串行化刷新；SSE 仅 `/admin/monitor/stream` 接受 `?accessToken=`，代理访问日志应脱敏；`admin` 不可创建/修改/删除 `super_admin`、不可踢 `super_admin` 会话；监控/菜单管理仅 `super_admin`；非 health Actuator 端点默认未暴露。
- 数据库首次初始化：`docker-single` 由 MariaDB 容器加载 `deploy/shared/mariadb/01-schema.sql`，后端启动时 Flyway 记录基线 V1 并执行幂等 V2；LXC 按 `deploy/lxc-multi-ct/README.md` 导入权威 schema（或空库交由 Flyway V1+V2）并启用事件调度器；既有库升级遵循 B07 迁移流程（备份 → 升级 → 校验 → 失败恢复），详见 `docs/operations/database-migration.md`。Redis 由 `redis-init.sh` 初始化。
- 备份/恢复、Redis 持久化、数据变更与版本回退限制见 `docs/operations/backup-restore.md`；任何恢复操作前先阅读并确认目标环境隔离、备份校验与回滚步骤。

## 8. 已完成任务与已知问题（截至 2026-12-23 合入后）

以下任务已合入主工作树并经测试验证（`clean verify` **280 tests 全绿**；详见 `README.md` 测试章节）：

- **B01 #25（已完成）**：构建/测试基线（Maven Wrapper、环境变量隔离、确定性夹具、隔离测试脚本、CI、README 测试章节；JaCoCo 门禁曾临时 10%，B02–B05 合入后恢复 30%）。
- **B02 #27（已修复）**：评分提交事务原子性——`submitScore` 通过 `BusinessException` 异常传播触发回滚，不再在 `@Transactional` 内捕获异常后正常返回；缓存失效、统计汇总重建、恶意标记重算统一在 `afterCommit` 执行；并发/冲突契约 `retryable`（`ResponseVO.retryable`）落地。
- **B03 #28（已修复）**：全部指标完整性校验（`REQUIRE_ALL_STANDARD_INDICATORS=true`）、指标重复/归属/范围校验；精度 `SCORE_MAX_SCALE=2`（去末尾 0 后 >2 位拒绝）、`SCORE_DECIMAL_LIMIT=99999999.99`；明细/总分服务端 `BigDecimal` 计算与汇总；所有校验在任何数据库写入之前完成。
- **B04 #29（已修复）**：并发控制——`project_group` 关联行 `FOR UPDATE` 行锁 + `selectByUniqueKeyForUpdate` 锁定读；首次插入命中唯一键 `DuplicateKeyException` 自动回退更新；无法自动处理时抛 `ScoringConflictException`（HTTP 200 + `code=409` + `retryable=true`，事务完整回滚）；不同用户/小组互不覆盖；并发/事务/幂等测试见 `scoring/`、`integration/scoring/`。
- **B05 #30（已修复，审计矩阵见 [docs/security/rbac-matrix.md](./docs/security/rbac-matrix.md)）**：`SecurityConfig` 收紧（`/admin/menus/**` 仅 super_admin；`/users/**`、`/groups/**`、`/reviewer-groups/**`、`/statistics/**`、`GET /projects`、`POST/PUT /projects/**`、`/projects/*/end`、`/projects/*/statistics|export/**`、标准写接口/概览仅 admin/super；`PUT /users/me/password` 保持所有已认证角色可用）；`GET /projects/{id}` 归属校验（管理员或已分配 `project_scorer`）；`admin` 不可创建/改/删 `super_admin`、不可踢 `super_admin` 会话；`TokenAuthenticationFilter` 每请求 DB 校验启用/删除并以 DB 角色为准；`refresh` 校验 DB 用户/角色/tokenVersion、轮换并拉黑旧 access `jti`、重放撤销会话；`ClientIpResolver` 代理信任边界（`app.security.trusted-proxies`，默认回环+私网）；`LogAspect` + `SensitiveDataMasker` 日志脱敏，登录/刷新/登出移除 `@LogRecord`；CORS 预检启用；未知已认证路由统一 404 `ResponseVO`、未认证 `/actuator/**` 401；`SystemMonitorIntegrationTest` 修复 Redis DB 硬编码。
- **G04-B #34（审计完成 + 批 1a 已实施）**：依赖审计报告 [docs/dependencies/dependency-audit-2026-12-23.md](./docs/dependencies/dependency-audit-2026-12-23.md)（OSV 122 公告、P0 清单、分批路线）；批 1a 已实施并验证（189 tests 全绿）：Boot 3.2.12 + Tomcat 10.1.63 + MariaDB 3.3.7 + Netty 4.1.137 + Jackson 2.18.13 + Lombok 1.18.36。残余风险：Boot 3.2/Spring 6.1 仍 EOL；BCrypt >72 字节截断（Security 6.2.8）、Jackson Redis default typing 公告、Tomcat 反代边界等仍需按报告批 1b/批 2 处置；未做漏洞 PoC。
- **B08 #32（已完成，46 项测试；Issue #46 增至 51 项）**：统计/异常标记/缓存一致性矩阵；修复 D0–D3（`tinyint(1)` 的 `is_malicious` 被 MariaDB JDBC 映射为 Boolean 导致摘要异常数恒 0/处理后均分未剔除异常样本；THRESHOLD/无离群/无评分分支未刷新摘要；恶意任务异步触发摘要重建导致 SUCCESS 不代表摘要完成）。新增 `docs/operations/statistics-consistency.md`。**Issue #46 已修复**同项目摘要重建并发死锁（项目行 `SELECT ... FOR UPDATE` 串行化，D4）；**仍未修**：无任务去重、`rebuildProjectStatisticsSummaryAsync` 无重试（失败仅日志）、无独立任务状态/手工 HTTP 入口。
- **F07-B #33（已完成，6 项测试）**：springdoc 2.5.0 + OpenAPI 3 契约快照 `docs/api/openapi.json`（63 paths/76 operations/146 schemas）+ `OpenApiContractTest`/`OpenApiDisabledTest` + `scripts/export-openapi.sh`；文档路径仅 super_admin，`OPENAPI_ENABLED` 控制；`commons-lang3` 覆盖 3.18.0。**未做**：错误响应/RBAC 逐操作建模、外部 validator、前端 TS 生成。
- **G06-B #35（已完成，39 项测试）**：`RequestIdFilter`（`X-Request-Id` 校验/生成、MDC、响应头、清理）、CORS 暴露头、logback `[%X{requestId:-}]`、`docs/operations/observability.md`；核对并测试现有 DB/Redis 诊断（`/admin/monitor/health|datasource|redis`、`/actuator/health` 权限与脱敏）。**未做**：异步/调度/SSE 线程 MDC、结构化 JSON 日志、跨服务追踪、构建/Schema 版本结构化暴露、DB/Redis DOWN 故障注入。
- **B07 #31（已完成）**：权威 Schema 与 Flyway 版本化迁移（`V1` 基线 + `V2` 旧部署升级；`deploy/shared/mariadb/01-schema.sql` 与 LXC 副本同步为 20 表 + 事件；历史脚本标记废弃；`check-schema-sync.sh` 已接入 CI）；详见 `docs/operations/database-migration.md`、`docs/adr/0002-schema-authority-and-migrations.md` 与 `deploy/shared/mariadb/README.md`。

**已知问题 / 接受风险 / 未验证项（未修复，不得写成已修复；完整清单见 rbac-matrix §10–§11）**：

- `endProject` 只把 `Project.status` 置为 `ended`、未更新 `end_date`；随后 `reconcileProjectStatuses`（调度/读路径/事件）可能按未来 `end_date` 将状态回写为 `ongoing`（既有项目状态逻辑问题，需另开 Issue 修复）。
- 登录/刷新未做暴力破解限流/锁定（建议网关或应用层后续补充）。
- CORS `app.cors.allowed-origins=*` 会以 `allowedOriginPatterns("*")` + 凭据运行，生产禁止 `*`；CSRF 关闭依赖 Bearer + HttpOnly Refresh Cookie + CORS 白名单 + SameSite/Secure。
- SSE `/admin/monitor/stream` 仅该路径接受 `?accessToken=`（EventSource 限制）；URL 可能进入 nginx/代理访问日志，应脱敏/禁用查询串记录，长期评估一次性 SSE ticket。
- refresh 严格单次轮换（无宽限期）：多标签/并发刷新未串行化可能触发重登；前端以 `refreshPromise` 串行化。
- `admin` 可查看/踢其他 `admin` 会话、可重置非 `super_admin` 用户密码（含其他 admin），仅禁止操作 `super_admin`；`admin` 仍可管理其他管理员账号（除删除/改角色/提权限制）。
- 服务层直调残留：`ReviewerGroupServiceImpl` list/detail、`MenuServiceImpl.isAdmin`、`GroupServiceImpl.getAllGroups` 的旧角色判断在 HTTP 层已由 `SecurityConfig` 收紧，但直接调用服务层不受保护（纵深防御待改进）；`submissions` 未限制仅 `normal` 提交（评审/管理员也可提交，属既有行为）。
- 统计摘要并发重建（B08 发现；Issue #46 已修复并发死锁）：同项目重建已由项目行 `SELECT ... FOR UPDATE` 串行化（`B08-ASYNC-03/04/05` 覆盖，0 死锁牺牲者）；**仍未修**：`rebuildProjectStatisticsSummaryAsync` 无重试（失败仅日志）、无摘要任务状态/手工重建入口、无任务去重；项目行锁期间引用 `project` 的子表写入（评分、`project_group`、`project_scorer`、`submission_record` 等）与项目编辑短暂等待，不同项目仅在项目行锁层面不互斥，摘要表共享索引并发/间隙锁未单独实测，大项目/长重建 `lock wait timeout` 未验证；既有锁序反转未修复（详见 `docs/operations/statistics-consistency.md` §6.2 第 11 项）。
- 请求 ID 边界（G06-B）：仅 HTTP 请求线程有 MDC；`@Async`/调度/SSE 推送无 requestId；`/admin/monitor/logs` 不含 requestId；无文件 appender/跨服务 traceId；监控错误摘要可能含 DB 账号/主机（不含口令，仅 super_admin 可见）。
- OpenAPI 边界（F07-B）：错误响应未逐接口建模、RBAC 角色未写入 operation、导出无响应体 schema、SSE 仅默认 schema；`OPENAPI_ENABLED` 默认开启（仅 super_admin 可访问），生产可按需关闭；未接外部 validator、未实测前端 TS 生成与真实反代/HTTPS。
- 代理信任默认含私网段（适配 Docker/LXC nginx）；若后端端口被不可信内网直达，应通过 `APP_SECURITY_TRUSTED_PROXIES` 收窄；伪造头仅影响登录审计 IP/位置，不影响认证授权。
- `/actuator` 非 `health` 端点默认未暴露；如需暴露须同时评估 `management.endpoints.web.exposure` 与安全规则；`/actuator/health` 返回原生 `{"status":"UP"}` 且需 `super_admin`。
- 生产实际 `APP_CORS_ALLOWED_ORIGINS`、`AUTH_REFRESH_COOKIE_*`、`JWT_SECRET`、`FILE_RECEIPT_SECRET`、`APP_SECURITY_TRUSTED_PROXIES` 与真实 nginx/HTTPS/LXC 行为未在本次验证（使用 MockMvc + 隔离环境验证逻辑）。
- 历史文档（`docs/project-logic-overview.md` 中“无状态”措辞、`docs/api-call.md`、`docs/architectural-plan*.md` 等）可能落后于当前实现；以 `ARCHITECTURE.md`、`docs/security/rbac-matrix.md`、源码与测试为准，修订历史文档时注意不要引入新的不实描述。

## 9. 修改前/后检查清单

修改前：

- [ ] 已读 `ARCHITECTURE.md` 相关章节与目标模块源码，确认依赖、事务、缓存、权限影响面。
- [ ] 已确认任务写作用域；跨范围修改已与协调者确认。
- [ ] 已确认不会连接/修改生产环境或真实数据，不提交凭据/备份/真实用户数据。

修改后：

- [ ] 相关单元/集成测试通过（当前全量 `clean verify` 285 tests；覆盖率门禁 30% 行覆盖），并新增/更新覆盖本次变更的测试；给出实际命令与结果。
- [ ] 未破坏 API 兼容与 `ResponseVO`/HTTP 状态语义（含 `409 + retryable`、500 `retryable=false`）；权限/归属/会话撤销/代理信任/日志脱敏按 `docs/security/rbac-matrix.md` 覆盖；事务内不吞异常、缓存失效/预热同步；schema 变更走 B07 机制。
- [ ] `git diff` 仅包含本任务范围；无 `.env`、`target/`、临时演练文件、真实凭据。
- [ ] 已同步 `ARCHITECTURE.md`、`README.md`、部署 README、`docs/operations/` 或 ADR（按 §6 表格）。
- [ ] 按 `.github/PULL_REQUEST_TEMPLATE.md` 填写测试结果、风险与回滚方案、关联 Issue。
