# GameEvalSys 后端部署

[单机 Docker](docker-single/README.md) · [LXC 多容器](lxc-multi-ct/README.md) · [数据库升级](../docs/operations/database-migration.md) · [作业存储](rustfs/README.md) · [AI 配置](#ai-评分辅助) · [返回项目首页](../README.md)

本目录包含面向生产/预生产环境的部署模板与共享初始化资产，**不会修改 `src/main/resources` 中的开发默认配置**。测试用隔离依赖在 `deploy/test/`，仅用于本地/CI 测试，禁止用于生产。

> 相关文档：部署架构与模块说明见 [../ARCHITECTURE.md](../ARCHITECTURE.md)；备份/恢复/Redis 持久化/版本回退见 [../docs/operations/backup-restore.md](../docs/operations/backup-restore.md)（演练记录：[backup-restore-drill-2026-12-23.md](../docs/operations/backup-restore-drill-2026-12-23.md)）；Schema 与迁移见 [../docs/operations/database-migration.md](../docs/operations/database-migration.md)、[../docs/adr/0002-schema-authority-and-migrations.md](../docs/adr/0002-schema-authority-and-migrations.md)（B07 #31 交付）；工程约束见 [../AGENTS.md](../AGENTS.md)。

作业文件存储可独立于 AI 开关启用。默认写本地，切换私有 S3 桶前先升级读取端。单机 RustFS、外部 S3 和隔离验收见[对象存储手册](rustfs/README.md)。

## 1. 目录结构

| 路径 | 用途 | 说明 |
|---|---|---|
| `docker-single/` | 单机 Docker Compose 部署 | 3 个常驻容器 `mariadb` + `redis` + `backend`，外加一次性 `redis-init` 容器；详见 [docker-single/README.md](./docker-single/README.md) |
| `lxc-multi-ct/` | LXC/Proxmox 多 CT 拆分部署 | `CT-DB`（MariaDB 原生）、`CT-REDIS`（Redis 原生）、`CT-APP`（仅 `backend` 容器）；详见 [lxc-multi-ct/README.md](./lxc-multi-ct/README.md) |
| `shared/` | Docker/LXC 共享的初始化资产 | `mariadb/01-schema.sql`（全新安装权威 Schema）、`redis/redis.conf`、`redis/redis-init.sh`；详见 [shared/README.md](./shared/README.md) |
| [test/](test) | 本地联调和隔离测试 | [测试脚本](../scripts/run-backend-tests.sh)默认使用 MariaDB 端口 `13306` 和 Redis 端口 `16380`。按[快速开始](../README.md#快速开始)联调时使用另一组端口和独立项目名 |
| [rustfs/](rustfs/README.md) | 私有对象存储 | 配置读写账号、迁移历史作业并验证附件下载，适用于 RustFS 或已有 S3 兼容桶 |

## 2. 环境与凭据约定

- 每个部署目录使用自己的 `.env`（从 `.env.example` 复制并修改）；`.env` 权限建议 `600`，**严禁提交到 Git**。仓库与文档中不得出现真实密码、JWT 密钥、数据库备份或真实用户数据。
- 启动前必须替换所有占位值：
  - `DB_ROOT_PASSWORD`、`DB_PASSWORD`、`MARIADB_ROOT_PASSWORD`、`REDIS_PASSWORD`：强随机口令；生产应用使用独立的最小权限数据库账号（见 LXC README 与 B07 迁移账号说明）。
  - `JWT_SECRET`：HS256 签名密钥，建议 ≥32 字节强随机值；修改会使所有已签发 Access Token 失效（用户需重新登录）。
  - `APP_ADMIN_INIT_*`：初始管理员仅在 `sys_user` 为空时创建；生产推荐使用 `APP_ADMIN_INIT_PASSWORD_HASH`（BCrypt，`$2a$/$2b$/$2y$` 开头），首次初始化完成后关闭 `APP_ADMIN_INIT_ENABLED` 并移除明文口令；`.env.example` 中的默认哈希对应公开示例口令，**禁止直接用于生产**。
  - `FILE_RECEIPT_SECRET`：上传回执校验密钥，必须 ≥32 字符且与 upload-bff 一致；两个 compose 已透传 `FILE_RECEIPT_SECRET` / `FILE_RECEIPT_ISSUER` / `FILE_RECEIPT_AUDIENCE`（缺省回退到开发占位值）。启用作业提交/上传功能前**必须**在 `.env` 中替换为强随机值并与 upload-bff 对齐。
  - `APP_CORS_ALLOWED_ORIGINS`：允许的前端来源（逗号分隔）；生产禁止 `*`。`docker-single` 与 LXC compose 均已透传，必须在 `.env` 中设置为实际前端来源。
  - `AUTH_REFRESH_COOKIE_*`：默认 `Path=/api/v1/auth/refresh`、`HttpOnly=true`、`Secure=true`、`SameSite=None`。假设前端/网关通过 `/api/v1/**` 反向代理到后端；若后端以根路径直连暴露，设为 `/auth/refresh`；纯 HTTP 环境需评估 `Secure`/`SameSite`（建议统一 HTTPS 终止）。
  - `APP_TIME_ZONE` / `TZ`：默认 `Asia/Shanghai`，与业务时间口径一致。
  - `FLYWAY_ENABLED`：Flyway 启动迁移开关，默认 `true`；仅排障/特殊迁移设为 `false`（关闭后不会自动升级 Schema，需自行确保已迁移）。
  - `OPENAPI_ENABLED`：OpenAPI 契约（`/v3/api-docs`、`/swagger-ui/**`）开关，默认 `true` 且仅 `super_admin` 可访问；生产不需要在线文档时设为 `false`（全部 404）。两个 compose 与 `.env.example` 已透传。
  - `APP_SECURITY_TRUSTED_PROXIES`：可信代理网段（默认回环+私网，适配 Docker/LXC nginx）；后端可能被不可信内网直达时收窄为仅反代地址。两个 compose 与 `.env.example` 已透传。
  - `UPLOAD_DIR` / `AI_SUBMISSION_UPLOAD_DIR`：下载或评分涉及本地作业时，后端容器需只读挂载与 upload-bff 相同的上传目录到 `/uploads`（compose 已加 `"${UPLOAD_DIR}:/uploads:ro"`），并将 `AI_SUBMISSION_UPLOAD_DIR` 指向容器内挂载路径（默认 `/uploads`）。挂载目录不可读时任务以 `AI_SOURCE_UNAVAILABLE` 失败，教师仍可人工评分；不要将上传目录以读写方式挂给后端。

## 3. 数据库初始化与 Schema（B07 / #31）

- **权威来源**：`shared/mariadb/01-schema.sql`（28 张业务表 + 索引/外键 + 菜单/角色菜单种子 + 事件 `update_project_status`）为全新安装权威 Schema；`lxc-multi-ct/ct-mariadb/01-schema.sql` 为同步副本（实测 `diff` 为空，修改时需保持同步）。
- **Flyway 版本化迁移（默认启用）**：`pom.xml` 引入 Flyway 11.8.2（`flyway-core` + `flyway-mysql`，覆盖 Spring Boot 管理的 9.22.3 以支持 MariaDB 11.4）；`application.yml` 配置 `spring.flyway.enabled=${FLYWAY_ENABLED:true}`、`locations=classpath:db/migration`、`baseline-on-migrate=true`、`baseline-version=1`、`validate-on-migrate=true`、`clean-disabled=true`。迁移链从 V1 空库基线开始。V2 补齐旧部署结构，V3 新增 AI 审计与预算，V4 加入可空评分分档，V5 新增统计报告表和运行租约字段，V6 新增互评名单与成员两表，V7 新增作业 AI 评分任务表、AI 参考分字段与「提交作业」「作业评分」菜单。
- **全新安装**：
  - `docker-single`：MariaDB 首次启动（数据目录为空）由 initdb 导入 `shared/mariadb/01-schema.sql`；后端启动时 Flyway 记录基线 V1，再执行幂等的 V2–V10。
  - LXC：可手工导入 `lxc-multi-ct/ct-mariadb/01-schema.sql` 后启动后端（同样记录 V1 基线并执行 V2–V10）；或仅创建空库 `gameeval`（utf8mb4），由后端启动时 Flyway 依次执行 V1–V10。
- **既有库升级**　先[备份](../docs/operations/backup-restore.md)并检查迁移历史。对已有表且无迁移记录的库，Flyway 先记录 V1 基线。对已有迁移记录的库，Flyway 只执行后续待迁移版本。例如，当前从 V6 升级会依次执行 V7–V10。权限、验证和恢复步骤见[数据库迁移手册](../docs/operations/database-migration.md)。
- **账号权限**：Flyway 需要 DDL 与 `EVENT` 权限（V1/V2 会创建事件）。`docker-single` 的 `MARIADB_USER` 被授予业务库全部权限，可直接迁移；LXC 可按 B07 建议拆分“迁移账号（DDL/EVENT）+ 运行账号（DML）”，不要长期用 root 作为应用账号。
- **禁止**直接对生产库执行临时 DDL 或手工修补汇总表；`FLYWAY_ENABLED=false` 仅限排障/特殊迁移（需自行确保 Schema 已迁移到位）。
- `src/main/resources/db/sql.sql`、`testSql.sql`、`sqlScheduler*.sql`、`db/devDataTransfer/*.sql` 为历史脚本/手工迁移（已标注废弃/归档），**不再作为新环境初始化依据**，不要据此建库。
- 修改 Schema 后必须同步：新增 `src/main/resources/db/migration/V{N}__*.sql`（已发布迁移不可改）、权威 `01-schema.sql`（shared 与 LXC 副本）、测试夹具、`docs/operations/database-migration.md` 与备份/恢复说明，并在旧版 schema 副本上演练升级。
- **验证与同步检查**：应用启动后 `gameeval` 共 **29** 张表（28 张业务表及 `flyway_schema_history`，历史表含 V1 与 V2–V10 成功记录；仅导入 schema 未启动时为 28）；事件 `update_project_status` 存在且 `@@event_scheduler=1`。权威 schema、LXC 副本与 Flyway 迁移的一致性检查使用 `./deploy/shared/mariadb/check-schema-sync.sh`。 CI（`.github/workflows/ci.yml`）已接入该检查（初始化测试库前运行）。

## 4. 数据库事件管理（项目状态自动更新）

`project.status` 由时间驱动（`not_started`/`ongoing`/`ended`）。数据库事件 `update_project_status` 每日执行同步；应用内 `CacheMaintenanceScheduler` 也会定时纠偏并失效缓存（双保险）。

- **权威 schema / Flyway V1、V2 只创建事件 `update_project_status`，不执行 `SET GLOBAL event_scheduler`**（应用/迁移账号通常非 SUPER，且 `SET GLOBAL` 仅临时生效、重启即失效）；事件调度器必须由数据库服务配置开启。
- Docker 单机：`deploy/docker-single/docker-compose.yml` 为 MariaDB 传入 `--event-scheduler=ON`。
- LXC 原生 MariaDB：需在 MariaDB 配置文件中设置 `event_scheduler=ON` 并重启（见 `lxc-multi-ct/README.md`），否则重启后事件不会执行。
- 部署后确认事件已创建并启用（在 `mariadb` 容器/CT-DB 上执行）：

```sql
USE gameeval;
SHOW EVENTS;
SHOW CREATE EVENT update_project_status;

SELECT EVENT_NAME, EVENT_SCHEMA, STATUS, EVENT_TYPE, INTERVAL_VALUE, INTERVAL_FIELD,
       STARTS, ENDS, LAST_EXECUTED, EVENT_DEFINITION
FROM information_schema.EVENTS
WHERE EVENT_NAME = 'update_project_status';
```

若事件缺失，不要在生产库手工补一条与仓库不一致的事件；先核对权威 schema（或 B07 迁移）并走变更记录。事件运维示例：

```sql
-- 暂停/恢复事件
ALTER EVENT update_project_status DISABLE;
ALTER EVENT update_project_status ENABLE;

-- 调整执行时间（示例：每日 03:00；需同步更新权威 schema/迁移脚本）
ALTER EVENT update_project_status
ON SCHEDULE EVERY 1 DAY
STARTS TIMESTAMP(CURRENT_DATE + INTERVAL 1 DAY, '03:00:00');
```

## 5. 备份、恢复与升级/回退

- 完整操作手册（MariaDB 逻辑备份/恢复、Redis AOF/RDB 持久化与恢复、数据变更与版本回退限制、生产隔离要求、演练记录）：[../docs/operations/backup-restore.md](../docs/operations/backup-restore.md)。**任何恢复操作前先阅读并确认目标环境、备份校验与数据丢失窗口。**
- 最低要求：
  - 每日至少一次全量逻辑备份（`mariadb-dump --single-transaction --quick --routines --events --triggers --hex-blob --default-character-set=utf8mb4 --add-drop-database --databases "$DB"`），保存到独立备份目录/异机介质，校验 `gzip -t` + `sha256sum` + `Dump completed`，定期在隔离环境做恢复演练。
  - 任何 Schema 迁移、版本升级、批量数据变更前先备份并校验；升级前记录当前镜像/产物版本以支持回退。
  - Redis 生产配置 `shared/redis/redis.conf` 已开启 AOF（`appendonly yes`、`appendfsync everysec`）与 RDB save 规则；Redis 只存运行态数据，丢失不影响业务数据但会要求所有用户重新登录；恢复 MariaDB 后必须清理应用 Redis DB（`FLUSHDB`，禁止 `FLUSHALL`）再启动后端。
  - 代码回退不会回滚数据库；旧版本必须与当前 Schema 兼容，否则需连同数据库备份一起回退并评估数据丢失窗口。

## 6. 配置一致性与部署注意事项（2026-12-23 核对）

已修复并验证（`docker compose config` 使用 `.env.example` 副本，不启动容器）：

- **环境变量透传**：`docker-single` 与 LXC 的 compose 均已透传 `.env.example` 中的 `APP_CACHE_*`、`APP_TIME_ZONE`、`APP_CORS_ALLOWED_ORIGINS`、`APP_SECURITY_TRUSTED_PROXIES`（B05）、`APP_STATISTICS_SUMMARY_BACKFILL_ENABLED`、`FILE_RECEIPT_SECRET/ISSUER/AUDIENCE`、`APP_ADMIN_INIT_*`、`JWT_*`、`AUTH_REFRESH_COOKIE_*`（以及各自的 DB/Redis 变量）。注意：**`.env` 中的变量只有被 compose 的 `environment` 引用才会进入容器**；新增配置项时必须同时更新 `.env.example`、compose `environment` 与 README。
- **MariaDB 端口**：`docker-single` 已改为 `127.0.0.1:13306:3306`（仅宿主机回环）；如确需远程访问数据库，请显式修改绑定地址并配置防火墙/VPN/隧道，禁止直接暴露公网。Redis 不映射宿主机。
- **上传回执**：`FILE_RECEIPT_SECRET` 缺省回退到开发占位值（应用可启动），生产必须在 `.env` 替换为 ≥32 字符强随机值并与 upload-bff 的 issuer/audience/密钥一致。
- **LXC compose**：已移除过时的 `version` 字段；`APP_CACHE_*`、`APP_TIME_ZONE`、`APP_CORS_ALLOWED_ORIGINS`、`APP_STATISTICS_SUMMARY_BACKFILL_ENABLED`、`FILE_RECEIPT_*` 已透传；`IP2REGION_XDB_PATHS` 默认加载 v4+v6 资源。
- **安全配置基线（B05，详见 [docs/security/rbac-matrix.md](../docs/security/rbac-matrix.md)）**：`APP_CORS_ALLOWED_ORIGINS` 生产禁止 `*`；`APP_SECURITY_TRUSTED_PROXIES` 默认 `127.0.0.0/8,::1/128,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16`（回环+私网，适配 Docker/LXC nginx），仅 `remoteAddr` 属于可信代理时才读取 `X-Forwarded-For`/`X-Real-IP`，若后端可被不可信内网客户端直达须收窄；refresh 为严格单次轮换（前端需串行化刷新）；仅 `/admin/monitor/stream` 接受 `?accessToken=`（代理访问日志需脱敏）；`/admin/menus/**`、`/admin/monitor/**`、`/actuator/**` 仅 `super_admin`；`admin` 不可操作 `super_admin` 账号/会话。
- **已知问题/接受风险（未修复）**：`endProject` 与状态纠偏的 `end_date` 冲突、登录/刷新无限流、CORS `*` 配置风险、SSE 查询参数令牌、严格 refresh 并发重登、服务层直调残留、非 `normal` 角色可提交等，完整清单见 rbac-matrix §10–§11；`JWT_SECRET`/`FILE_RECEIPT_SECRET` 等生产必须覆盖占位值。

仍需部署方注意：

1. **`APP_REDIS_USER*` 为可选 ACL 预置**：`redis-init.sh` 仅在 `APP_REDIS_USER_PASSWORD` 非空时执行 `ACL SETUSER`；当前后端使用默认用户 + `REDIS_PASSWORD` 认证，不消费该 ACL 用户；ACL 用户为运行时创建，不随 RDB/AOF 持久化（Redis 重启后需重新初始化）。保持 `APP_REDIS_USER_PASSWORD` 为空即可。
2. **Refresh Cookie 路径**：默认 `/api/v1/auth/refresh` 依赖反代前缀；后端直连根路径时改为 `/auth/refresh`；`Secure=true` + `SameSite=None` 需 HTTPS。
3. **初始管理员默认值**：`.env.example` 中的 `APP_ADMIN_INIT_PASSWORD_HASH` 对应公开示例口令 `admin123`，仅用于首次初始化演示；生产必须替换或关闭初始化。
4. **B07 Schema/迁移（Flyway）**：Flyway 默认在应用启动时运行（`FLYWAY_ENABLED` 可临时关闭）；`docker-single` 仍由 MariaDB initdb 导入 `01-schema.sql`，随后 Flyway 记录 V1 基线并执行 V2–V10；LXC 可选择导入 schema 或空库交由 Flyway 执行 V1–V10。迁移/失败恢复/权限细节与验证记录以 [../docs/operations/database-migration.md](../docs/operations/database-migration.md)、`deploy/shared/mariadb/README.md`、`deploy/lxc-multi-ct/ct-mariadb/README.md` 与 ADR-0002 为准；若后续 compose 的数据库初始化方式调整（例如完全由 Flyway 接管），同步更新本目录下各 README。
5. **应用数据库账号权限**：Flyway 由应用启动执行时，应用账号需要相应 DDL/`EVENT` 权限；docker-single 的 `MARIADB_USER` 已具备业务库全部权限；LXC 建议按 B07 的迁移账号/运行账号拆分建议配置，不要长期使用 root。

## 7. 监控与排障入口

- 容器状态：`docker compose ps`（`docker-single` 目录）或 `docker ps`（LXC 的 CT-APP）。
- 日志：`docker compose logs -f backend`、`docker compose logs -f mariadb`、`docker compose logs -f redis`。
- 应用监控（需 `super_admin` 登录）：`GET /admin/monitor/health`、`/admin/monitor/dashboard`、`/admin/monitor/datasource`、`/admin/monitor/redis`、`/admin/monitor/logs`；SSE：`/admin/monitor/stream?accessToken=<accessToken>`（仅该路径允许查询参数令牌）。
- 健康检查：MariaDB/Redis 由 Compose healthcheck 保障；`backend` 依赖 `mariadb` 健康 + `redis-init` 成功完成后启动。`/actuator/health` 受 `ROLE_super_admin` 保护。

## AI 评分辅助

评分标准草稿和统计报告均默认关闭。Docker 和 LXC 的后端 Compose 使用相同的环境变量，见对应的 `.env.example`。启用前须审批数据范围、模型服务和预算。验证使用合成数据和隔离的本机模拟服务。

| 变量 | 默认值与生效条件 |
| --- | --- |
| `AI_ENABLED` | 总开关，默认 `false` |
| `AI_RUBRIC_ENABLED`、`AI_REPORT_ENABLED` | 草稿与报告各自的开关，均默认 `false`。各功能需同时打开总开关、配置对应预算及模型服务 |
| `AI_REVIEW_ENABLED`、`AI_REVIEW_DAILY_TOKENS` | 教师截止后复核开关与独立的上海自然日额度，默认 `false` 和 `0`。仍需总开关、DeepSeek 配置、分钟限额及权限 |
| `AI_SUBMISSION_ENABLED` | 作业 AI 评分参考开关，默认 `false`。需同时打开总开关、配置 DeepSeek、分钟限额和 `AI_SUBMISSION_DAILY_TOKENS > 0` |
| `AI_SUBMISSION_DAILY_TOKENS` | 作业 AI 评分独立的上海自然日 Token 上限，默认 `0`（关闭）。学生提交和教师采纳不消耗此额度；后台模型调用按请求上限预留、按实际结算 |
| `AI_SUBMISSION_WORKER_ENABLED` | 默认 `true`，控制该实例是否领取作业评分任务；多实例部署可只在一台开启工作线程。界面保存后以界面开关为准，实时应用 |
| `AI_SUBMISSION_WORKERS` | 每实例工作线程数，默认 2，允许 1–16。界面可修改，但已启动实例的工作线程数需重启后端后完全生效 |
| `AI_SUBMISSION_QUEUE_LIMIT` | 全局排队上限，默认 100，允许 1–10000；队列满时任务以 `AI_QUEUE_FULL` 失败，不调用模型 |
| `AI_SUBMISSION_LEASE_SECONDS` | 默认 150，下限为 `AI_SUBMISSION_TIMEOUT_SECONDS + 5`，上限 600；进程中断后过期任务按失败收尾，不重试超时调用 |
| `AI_SUBMISSION_UPLOAD_DIR` | 服务端读取上传材料的只读目录根，默认 `./uploads`；容器部署通常为 `/uploads`，由 compose 将 `UPLOAD_DIR` 只读挂载到该路径。不得配置到不受控目录 |
| `AI_REPORT_WORKER_ENABLED` | 默认 `true`，控制该实例是否领取任务。API 能力由功能开关和配置决定，启用报告时至少要有一个实例运行工作线程。界面保存后以界面开关为准，实时应用 |
| `AI_REPORT_WORKERS` | 每实例工作线程数，默认 2，允许 1–16。界面可修改，但已启动实例的工作线程数需重启后端后完全生效 |
| `AI_REPORT_QUEUE_LIMIT` | 全局排队上限，仅计待领取报告。默认 100，允许 1–10000，队列满时拒绝新任务 |
| `AI_REPORT_LEASE_SECONDS` | 默认 60，下限为 `AI_REPORT_TIMEOUT_SECONDS + 5`，上限 600 |
| `AI_ENDPOINT` | 默认空。默认仅接受精确地址 `https://api.deepseek.com/chat/completions`。如使用自建/受控 OpenAI 兼容网关，必须把完整地址同时写入 `AI_ALLOWED_ENDPOINTS`；不接受查询参数、片段或 userinfo，不跟随重定向。启用自定义地址后 API Key 会发送到该地址，只允许受信任网关 |
| `AI_ALLOWED_ENDPOINTS` | 默认空。逗号分隔的额外完整地址白名单（精确匹配，仅 `http`/`https`，禁止 userinfo、查询参数、片段）。为空时只能使用官方 DeepSeek 地址；只应填写受信任网关。修改后需重启后端。仅用于首次界面保存前的环境变量模式；在界面保存后，界面填写的地址与模型会成为精确白名单并覆盖此项 |
| `AI_PROVIDER`、`AI_MODEL` | 供应商字段仍固定为 `deepseek`（默认，自定义网关也沿用该审计标识）。模型默认空，须明确选用内置 `deepseek-flash`/`deepseek-v4-pro`，或使用显式写入 `AI_ALLOWED_MODELS` 的模型名。两者写入运行审计。界面保存配置后模型以界面值为准 |
| `AI_ALLOWED_MODELS` | 默认空。逗号分隔的额外模型名白名单（精确匹配）。与 `AI_ALLOWED_ENDPOINTS` 同时配置后，才允许使用非内置模型访问已授权网关。仅用于首次界面保存前的环境变量模式 |
| `AI_API_KEY` | 首次启动的初始值，可仍在后端运行时注入；也可由超级管理员在「AI 配置」界面填写并以 AES-GCM 密文保存到 `ai_settings`。界面保存成功后，数据库密钥优先于环境/启动注入密钥；留空保存不覆盖已有密钥。禁止提交环境文件、输出解析后的容器配置或记录上游请求 |
| `APP_SETTINGS_ENCRYPTION_KEY` | 可选但生产建议明确配置。AI 配置界面保存 API Key 时的 AES-GCM 主密钥（建议 32 位以上随机字符串）；所有后端实例必须一致并妥善备份。留空时回退使用非默认占位值的 `JWT_SECRET` 派生；两者均为空或默认占位时，界面拒绝保存 API Key。主密钥轮换或更换会导致已存密文无法解密，需在界面重新填写 Key |
| `AI_DAILY_TOKENS`、`AI_REPORT_DAILY_TOKENS`、`AI_SUBMISSION_DAILY_TOKENS` | 草稿、报告与作业 AI 评分各自按上海自然日计量的全局 token 上限。均默认 0 |
| `AI_REQUESTS_PER_MINUTE` | 共享同一个限额值，草稿、报告、复核与作业评分按功能分别计单用户每自然分钟调用次数。默认 0 |
| `AI_RUBRIC_MAX_OUTPUT_TOKENS`、`AI_RUBRIC_TIMEOUT_SECONDS` | 新建和修订评分标准。默认 8192 token、90 秒，超时可设 1–100 秒 |
| `AI_SUBMISSION_MAX_OUTPUT_TOKENS`、`AI_SUBMISSION_TIMEOUT_SECONDS` | 作业评分。默认 8192 token、120 秒，超时可设 1–300 秒 |
| `AI_REPORT_MAX_OUTPUT_TOKENS`、`AI_REPORT_TIMEOUT_SECONDS` | 统计报告。默认 512 token、30 秒，超时可设 1–300 秒 |
| `AI_REVIEW_MAX_OUTPUT_TOKENS`、`AI_REVIEW_TIMEOUT_SECONDS` | 互评复核。默认 256 token、30 秒，超时可设 1–30 秒 |
| `AI_RUBRIC_BRIEF_MAX_CHARS` | 新建草稿的简述上限，默认 8000 字符，可设 20–8000 |
| `AI_SUBMISSION_MATERIAL_MAX_CHARS` | 作业与答辩合计字符上限，默认 32000，可设 2000–64000 |

各项输出上限可设 1–32768 token。模型上下文还要容纳系统提示、输入材料、评分标准和结构说明。配置前应按实际模型容量预留空间。草稿与作业首次输出最多 4096 token，仍受各自较低的上限约束。若模型以 `length` 结束、用量可信且有更高可用上限，允许按该业务上限重新生成一次。扩容与格式修复共用一次机会，共享截止时间，每次分别预留和结算额度。

旧环境变量 `AI_MAX_OUTPUT_TOKENS` 和 `AI_TIMEOUT_SECONDS` 仅在未指定对应业务变量时生效。未指定超时时，若旧租约不足以容纳报告或作业的新默认值和 5 秒余量，沿用原 25 秒超时。V9 保留旧配置行的输出上限、超时与 2000/20000 字符限制。超管点「填入推荐值」可预览新值和租约，核对后点「保存配置」生效。此操作不改变每日预算或开关。

> 配置来源：在超级管理员首次通过「AI 配置」界面保存前，上表 `AI_*` 环境变量是启动时的配置来源；保存后，数据库单行 `ai_settings` 成为唯一来源（重启仍以数据库为准），之后修改上述环境变量不会覆盖界面配置（`AI_SUBMISSION_UPLOAD_DIR`、报告异常阈值和 `AI_PROVIDER` 仍仅由环境/代码管理）。部署前如需完全以环境变量管理，不要保存界面配置；已经保存的，需由超管在界面调整，或在停服备份后删除 `ai_settings` 行并重启回退到环境变量（会丢失界面配置和已加密保存的 Key）。

### 超管界面配置 AI（`/super-admin/ai-settings`）

超级管理员登录后进入「后台管理 → AI 配置」；对应接口 `GET/PUT /admin/ai-settings` 仅 `super_admin` 可访问（admin/scorer/normal 均为 403），菜单编码 `super-ai-settings`，随 V8 迁移与 `01-schema.sql` 创建。页面可维护：

- 总开关与功能开关：`AI_ENABLED`、打分标准草稿/调整、评审复核、统计报告、作业 AI 评分；
- 模型接入：完整 Chat Completions 地址、模型名（如内置 `deepseek-flash`/`deepseek-v4-pro` 或自建网关模型）、API Key（只写不回显，留空保持原 Key）；
- 各业务的每日 Token 预算、单次最大输出和模型超时，草稿与作业材料输入上限，以及共用的每分钟请求上限；
- 后台任务：报告/作业评分 worker 开关、工作线程数、租约时长、队列上限；
- 只读展示：供应商标识固定 `deepseek`、限流/租约合法性、各功能运行时就绪状态、配置来源、修订号与最后修改人/时间、只读上传目录。上传目录（`AI_SUBMISSION_UPLOAD_DIR`）与报告异常阈值不在界面修改。

保存行为与安全约束：

- `PUT` 先校验地址（仅 `http`/`https`、含主机、不允许 userinfo/查询参数/片段）、模型名格式、Key 格式（8–512 位可打印 ASCII）、数值范围、`租约 ≥ 超时 + 5`、`启用功能时对应预算 > 0` 以及 `启用任意功能前必须已有 Key`。校验失败不写库、不部分生效。
- 保存成功后写入 `ai_settings`（`revision` 递增）并立即应用到当前实例：开关、地址/模型（同时成为精确白名单）、预算、限流、超时、worker 开关、租约/队列等实时生效；已启动进程的工作线程数变更需重启后端完全生效；启用 AI/worker 后最长约 5 秒开始领取任务。多实例部署通过每约 5 秒比较 `revision` 自动重载，约 5 秒内生效；各实例必须共享同一 `APP_SETTINGS_ENCRYPTION_KEY`（或同一 `JWT_SECRET`）。
- API Key 用 AES-256-GCM 加密后存入 `ai_settings.api_key_ciphertext`；`GET` 只返回 `apiKeyConfigured` 与 `apiKeySource`（`database`/`runtime`/`none`），永不返回明文/密文；审计切面对 `PUT` 关闭请求与响应体记录（`includePayload=false`），应用日志不记录 Key。保存 `PUT` 请求本身仍含明文 Key，生产必须走 HTTPS，避免经不可信代理。
- 界面填写的地址与模型会被精确授权，Key 会发送到该地址；仅填写受信任网关。`apiKeySource=runtime` 表示 Key 只来自本次启动注入，重启后失效；重新在页面填写 Key 并保存即可加密持久化。当加密主密钥变更导致旧密文不可解密时，页面显示 Key 未配置/不可用，需重新填写保存。
- 界面保存后，停用/启用与额度调整一律以界面为准；仅改环境变量不会覆盖数据库配置。

### DeepSeek 接入与升级

按 [DeepSeek 官方说明](https://api-docs.deepseek.com/zh-cn/api/create-chat-completion) 使用非流式 Chat Completions。草稿、调整和报告都显式关闭思考模式，使用 `json_object`。系统消息包含输出结构，服务端仍校验草稿业务规则或报告候选键。只接收正常结束的非空正文。输出被截断、只有空白或只含推理内容时不交付，仍核算已消耗的用量。

1. 先停止受理新任务，等待旧任务完成，核对未结算用量。所有实例统一升级，保留旧审计与报告。提示词版本更新为 `rubric-v2` 和 `report-v2`，结构版本不变。旧任务不自动换模型续跑，勿将已使用的请求标识重用于新任务。
2. 未获授权时保持总开关、功能开关关闭，地址、模型和密钥留空，预算为零。正式启用前按能力确认外发材料、使用人、地区、留存与删除、预算和计量。仅在后端注入专用密钥。不要将旧服务凭据沿用到 DeepSeek。
3. 授权后按表配置地址、模型、分钟限额和对应每日额度，再打开总开关及获准功能开关。检查管理员的 `GET /ai/capabilities`。该查询只反映本地配置及权限，无法验证密钥是否有效或账户额度是否充足。
4. 旧的 `openai-compatible`、其他模型名、非官方地址或缺失配置会关闭两项能力，不尝试备用服务。回滚前关闭全部 AI 功能、撤下密钥并确认停止外呼。手工维护标准和学生互评不依赖此配置。

### 作业 AI 评分参考

作业 AI 评分只在项目开启 `enable_ai_scoring` 且后端配置可用时生效。学生提交后不会在请求线程调用模型，而是在事务提交后登记后台任务；后台 worker 按路径从本地目录或私有对象存储读取上传材料（只读、校验大小与 SHA-256），提取文本后按项目评分标准生成逐指标参考分。参考分只写入 `submission_score(scorer_type='ai', is_final=0)`，不改变最终成绩；教师在「作业评分」工作台查看、调整并确认后，才写入 `submission_record.final_score`。教师也可完全不使用 AI 直接人工评分。

V10 将已有项目设为答辩材料必交，保留历史附件。请同步升级前后端后再开放选交或不收取。仅有项目文件时仍遵守每个文件的提取上限，现场答辩由教师核实。

上传入口沿用 upload-bff 白名单，项目可上传 ZIP、RAR、7z，答辩可上传 PPT、PPTX、PDF。评分器只解析普通 ZIP 和可读的答辩文件。请将 Word、Excel、源码和说明放入 ZIP。支持 PDF、DOC/DOCX、PPT/PPTX、XLS/XLSX、常见文本和源码，PDF 最多读前 100 页。暂不支持 RAR、7z、ZIP64、嵌套压缩包和扫描件 OCR。文件校验失败或全部材料不可用时返回 `AI_SOURCE_*`。仅部分可解析时，教师可在判断说明中查看读取限制，仍可人工评分。

| 每个 ZIP 的处理阶段 | 上限 |
| --- | --- |
| 查看中央目录 | 普通 ZIP 最多 65,534 个条目（含目录），目录信息最多 8 MiB |
| 筛选评分材料 | 最多 10,000 个候选文件。先排除目录、依赖和构建产物（如 `node_modules`、`target`、`build`、`.gradle`、`site-packages`、`cmake-build-*`），再按支持的格式、路径唯一性及解压后大小（非空且不超过 5 MiB）计数。仅评分时筛选，保留原始压缩包和文件序号 |
| 打开候选文件 | 250 个，其中 Office 和 PDF 合计至多 12 个。单个解压后 5 MiB，累计读取预算 25 MiB |
| 本地候选文本 | 每份报告类材料 64,000 字符，每份说明或源码 16,000 字符，累计 1,200,000 字符 |
| 选入模型的材料 | 每个上传文件正文至多占总上限的 60%（默认 19,200 字符，含包内片段编号），项目与答辩连同文件标签合计默认至多 32,000 字符。评分标准和系统提示另计 |

教师看到的“提取”指本地得到可用文本，“选入”指实际提供给模型的文件节选。`【P939-3】` 表示项目包中第 939 个非目录文件的第 3 个片段，序号按包内原始目录顺序计算。服务端拒收未知编号，教师仍需核实引用与得分是否相符。模型无法判断未入选的内容或现场表现。输出须通过结构、指标覆盖、分值范围、精度及文本长度检查，总分由服务端汇总，非法输出最多修复一次。

服务端不主动附加学生账号、上传路径和 ZIP 文件名，不运行学生代码。ZIP 内过滤常见敏感行和配置，DOCX 跳过可识别的身份及自评表。筛选无法保证正文、提交说明或答辩材料中没有个人信息或密钥，外发前需确认材料范围。提示词、原文、响应及密钥不得写入日志。

本次作业提示版本为 `submission-v2`。升级前暂停新任务并排空旧队列及运行中任务，统一切换所有工作节点。版本不匹配的任务会被拒绝，历史成绩不自动重评。异常时关闭作业 AI 评分，保留人工评分，等待外呼结算后回退后端版本，核对未结算用量，不自动补发。扩展解析规模前应评估 Office 和 PDF 解析进程的内存与隔离要求。方案与验收见[架构说明](../ARCHITECTURE.md#作业材料处理方案与取舍)。

启用前须完成数据范围与预算审批，并确认后端有权读取作业（以下为本地目录示例）（首次启用推荐直接由超管在「AI 配置」界面填写地址、模型、Key 与预算后保存；界面保存后环境变量不再覆盖开关/额度/地址/模型）：

```yaml
# compose 已包含等价配置（以 deploy/docker-single 为例）
services:
  backend:
    environment:
      AI_SUBMISSION_UPLOAD_DIR: /uploads
    volumes:
      - "${UPLOAD_DIR:-./data/uploads}:/uploads:ro"
```

在 `.env` 设置 `UPLOAD_DIR` 指向 upload-bff 实际存储目录（两个部署模板的默认值见各自 `.env.example`；需与 upload-bff 配置一致），然后打开 `AI_ENABLED=true`、`AI_SUBMISSION_ENABLED=true`、`AI_SUBMISSION_DAILY_TOKENS`、`AI_ENDPOINT=https://api.deepseek.com/chat/completions`、`AI_MODEL=deepseek-flash|deepseek-v4-pro`、`AI_REQUESTS_PER_MINUTE` 并在后端运行时注入 `AI_API_KEY`。使用其他受控 OpenAI 兼容网关时，把完整 Chat Completions 地址写入 `AI_ENDPOINT` 与 `AI_ALLOWED_ENDPOINTS`，把模型名写入 `AI_MODEL` 与 `AI_ALLOWED_MODELS`；网关需支持后端使用的非流式 Chat Completions、`response_format=json_object`、`thinking.type=disabled` 和 `finish_reason=stop`/`usage` 字段。完成后可用管理员打开项目 AI 标志、提交一份合成作业，确认 `GET /submissions/{id}/ai-score` 状态从 `QUEUED`/`GENERATING` 变为 `READY`，再以另一账号确认学生看不到 AI 分、教师确认后才显示最终分。

停用：若已通过「AI 配置」界面保存过配置，由超管关闭「作业 AI 评分」开关（必要时再关闭总开关）并保存，各实例约 5 秒内生效、无需重启；若尚未保存过界面配置，则在所有实例设置 `AI_SUBMISSION_ENABLED=false`（并视需要 `AI_SUBMISSION_DAILY_TOKENS=0`）后重启/重建后端。排队任务按功能关闭失败，已生成的历史参考分保留但不再生成新结果。仍有本地附件下载需求时保留只读挂载。仅关闭 AI 评分不影响学生提交和教师人工评分。

### 互评截止后的教师复核

合成验证使用每组至少三名有资格的独立评分人。项目状态计算、评分提交和复核共用 `APP_TIME_ZONE`（默认 `Asia/Shanghai`），不再用 JVM 默认时区判断能否交分。升级前核对数据库中的评分起止时间所采用的时区，并确保各实例一致。若原 JVM 与应用时区不同，先核实已有项目的评分窗口。项目评分结束时间按应用时区判断，截止时刻仍可交分，严格晚于该时刻才允许复核。没有定时自动调用。复核统计包含已标记的交分，不等于排名有效样本。交分时没有冻结评分标准版本，仅列出组级总分差异并提示限制。模型只能选取已有匿名事实键。不会向供应商传输姓名、用户或分组标识、作品、单份分数、指标文案及教师信息。

复核采用 `REVIEW` 独立账本，单次同步生成，不自动重试。审计保留操作摘要、来源指纹、版本、状态与计量，不保存正文。启用前单独批准数据范围、额度、审计保留及删除条件。停用：界面已保存过配置时关闭「评审 AI 复核」并保存（多实例约 5 秒内生效），否则在所有实例关闭 `AI_REVIEW_ENABLED` 并重启；确认 `submissionReview=false`。回退先停用再恢复上个版本，避免在请求处理中切换版本。无需迁移数据库。手工评分、互评及统计正常使用。

### 评分标准草稿

每次首调和修复都预留请求 JSON 的 UTF-8 字节数加 1024 余量及最大输出 token，按实际用量结算。该上界按字节分词模型估算，需先与获准供应商的实际计量核对。用量缺失、总量矛盾、结算失败或请求结果未知时保留占用，以调用明细的 UNKNOWN 状态人工核查，不自动补发。错误体、缺失候选不触发修复。若截断用量可信且已无扩容机会，返回 422 和 `AI_OUTPUT_TRUNCATED`。关闭能力后仍会清理超时租约。不得把本地估算当成供应商硬性账单上限。

前端使用异步新建和调整，任务结果只在发起实例内存保留 3 分钟，最多 64 项。多实例需让轮询回到同一实例。重启后未取回的草稿失效，关闭页面只会停止等待。旧同步客户端需按生成时限调整代理读超时。每个实例最多同时执行 20 个生成请求。不排队，饱和时返回 503。连接池等待、预留、外呼、结算和成功写回共用剩余时限，其中预留 100 毫秒供收尾及返回错误。预留超时回滚两个额度桶。预留提交后若能确认尚未发送，标记 NOT_SENT 并退回对应分钟及当日额度。超时后不再调用供应商或交付草稿。失败收尾的 SQL 使用单独的 1 秒上限，调用方不等待超出请求时限的清理。收尾失败由到期租约兜底，未能确认的计量仍需人工核对。

### 统计报告

- 管理员提交后由后台队列生成，历史和详情可轮询。可重试的失败由管理员显式发起，已冻结的快照随报告复用。已完成报告可导出 DOCX 或 PDF，文件由后端离线渲染。PDFBox 从应用包加载 `fonts/GameEvalReportSC-Regular.ttf`，许可证随包放在 `fonts/OFL.txt`，渲染无需联网或安装宿主字体。
- 每次调用按请求 JSON 的 UTF-8 字节数加 1024 余量及最大输出 token 预留预算。收到有效用量时记实际值，确认未发送时退还分钟与当日占用，未知用量保留预留值。槽位在任务被领取时释放。模型输出校验失败且首调用量明确时，生成可进行一次修复。
- 外呼输入限于后端生成的去标识化候选句与限制说明，供应商仅选择候选键。姓名、原始账号和业务 ID、评分原始记录、链接与附件应留在业务系统。冻结快照仍含内部 ID 的别名映射，聚合内容也可能经小样本关联识别个人。按业务个人数据保护数据库、备份和下载件。限制读取与分发范围，按获批的保留期限处置，排障只看汇总状态及错误码。

#### 统计线索阈值

所有实例使用同一组配置。只在新快照采集时读取，冻结版本、报告限制说明、重试以及两种导出均沿用当次口径。变更后重启后端。配置无效时任务报 `REPORT_THRESHOLDS_INVALID`，修正后可显式重试，历史与原统计仍可读取。

| 环境变量 | 默认值及允许范围 |
| --- | --- |
| AI_REPORT_MIN_VALID | 小组排名和比较所需有效样本数，默认 3，整数 3–10000 |
| AI_REPORT_MIN_POPULATED_GROUPS | 同指标至少有有效样本的小组数，默认 2，整数 2–10000 |
| AI_REPORT_BELOW_POINTS | 低于项目同指标的百分点数，默认 15 |
| AI_REPORT_SPREAD_PERCENT、AI_REPORT_SPREAD_MIN | 极差须同时满足满分的 20% 和 2 分，绝对分值范围 0.01–99999999.99 |
| AI_REPORT_MIN_GAP_GROUPS | 评委同一指标最少配对组数，默认 3，整数 3–10000 |
| AI_REPORT_DIRECTION_RATIO | 同向组占全部配对组的比例。默认 2/3，取 2/3 至 1 的分数，分子分母均为 1–10000 的整数 |
| AI_REPORT_GAP_PERCENT | 有符号均差绝对值占满分的百分比，默认 10 |
| AI_REPORT_MIN_ABNORMAL_COUNT | 触发复核线索的异常数，默认 1，整数 1–10000，实际异常数始终展示 |

百分比、百分点均输入 0.01 至 100 的数值，省略百分号。百分比、百分点和绝对分值最多两位小数。

### 停用与收尾

1. 收口对应入口的新流量，等待在途调用结束。报告队列仍可由已启用的工作实例消化，先完成或核对待处理任务。切换供应商或模型之前也应先做此检查。
2. 将对应功能开关设为 `false`；若停用全部 AI，再将总开关设为 `false`。已通过超管「AI 配置」界面保存过配置时，直接在界面关闭并保存，各实例约 5 秒内同步生效，无需重启；尚未保存过界面配置时，才在所有实例修改环境变量并重启/重建容器（Compose 使用 `docker compose up -d backend`）。以管理员验证 `GET /ai/capabilities` 中对应字段为 `false`。停用报告后历史、详情和导出入口也会关闭。
3. 保持新版后端运行以清理遗留任务。禁用报告但保留报告工作线程时，约每 5 秒尝试收尾；关闭工作线程也有每分钟一次的超时清理，逐条处理到期至少 15 分钟的任务。检查 `ai_generation_run` 中 `REPORT` 的 `QUEUED`、`RUNNING` 与 `ai_statistics_report` 的 `GENERATING` 是否清零。对 `ai_generation_call` 中的 `UNKNOWN` 仅做人工计量核对，避免重发。
4. 保留 V3–V10 结构和审计数据。涉及恢复旧版产物或数据库时，按[备份恢复手册](../docs/operations/backup-restore.md)确认回退顺序；恢复包含 `ai_settings` 的备份时需保持原加密主密钥，否则已保存的 API Key 需重新填写。
