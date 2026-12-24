# Deployment Assets

本目录包含面向生产/预生产环境的部署模板与共享初始化资产，**不会修改 `src/main/resources` 中的开发默认配置**。测试用隔离依赖在 `deploy/test/`，仅用于本地/CI 测试，禁止用于生产。

> 相关文档：部署架构与模块说明见 [../ARCHITECTURE.md](../ARCHITECTURE.md)；备份/恢复/Redis 持久化/版本回退见 [../docs/operations/backup-restore.md](../docs/operations/backup-restore.md)（演练记录：[backup-restore-drill-2026-12-23.md](../docs/operations/backup-restore-drill-2026-12-23.md)）；Schema 与迁移见 [../docs/operations/database-migration.md](../docs/operations/database-migration.md)、[../docs/adr/0002-schema-authority-and-migrations.md](../docs/adr/0002-schema-authority-and-migrations.md)（B07 #31 交付）；工程约束见 [../AGENTS.md](../AGENTS.md)。

## 1. 目录结构

| 路径 | 用途 | 说明 |
|---|---|---|
| `docker-single/` | 单机 Docker Compose 部署 | 3 个常驻容器 `mariadb` + `redis` + `backend`，外加一次性 `redis-init` 容器；详见 [docker-single/README.md](./docker-single/README.md) |
| `lxc-multi-ct/` | LXC/Proxmox 多 CT 拆分部署 | `CT-DB`（MariaDB 原生）、`CT-REDIS`（Redis 原生）、`CT-APP`（仅 `backend` 容器）；详见 [lxc-multi-ct/README.md](./lxc-multi-ct/README.md) |
| `shared/` | Docker/LXC 共享的初始化资产 | `mariadb/01-schema.sql`（全新安装权威 Schema）、`redis/redis.conf`、`redis/redis-init.sh`；详见 [shared/README.md](./shared/README.md) |
| `test/` | 隔离测试依赖（B01 #25） | `docker-compose.yml`（MariaDB 11.4:13306 + Redis 7:16380）与 `init-test-db.sh`；仅本地/CI 使用；由 `../scripts/run-backend-tests.sh` 调用，**不得指向生产** |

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

## 3. 数据库初始化与 Schema（B07 / #31）

- **权威来源**：`shared/mariadb/01-schema.sql`（20 张表 + 索引/外键 + 菜单/角色菜单种子 + 事件 `update_project_status`）为全新安装权威 Schema；`lxc-multi-ct/ct-mariadb/01-schema.sql` 为同步副本（实测 `diff` 为空，修改时需保持同步）。
- **Flyway 版本化迁移（默认启用）**：`pom.xml` 引入 Flyway 11.8.2（`flyway-core` + `flyway-mysql`，覆盖 Spring Boot 管理的 9.22.3 以支持 MariaDB 11.4）；`application.yml` 配置 `spring.flyway.enabled=${FLYWAY_ENABLED:true}`、`locations=classpath:db/migration`、`baseline-on-migrate=true`、`baseline-version=1`、`validate-on-migrate=true`、`clean-disabled=true`。迁移脚本：`V1__baseline_schema.sql`（与权威 schema 主体一致的基线，供空库直接建表）与 `V2__upgrade_from_legacy_deploy_schema.sql`（旧版 deploy schema → 当前的幂等增量升级，只新增不删除）。
- **全新安装**：
  - `docker-single`：MariaDB 首次启动（数据目录为空）由 initdb 导入 `shared/mariadb/01-schema.sql`；后端启动时 Flyway 记录基线 V1，再执行幂等 V2（无操作）。
  - LXC：可手工导入 `lxc-multi-ct/ct-mariadb/01-schema.sql` 后启动后端（同样 baseline V1 + 幂等 V2）；或仅创建空库 `gameeval`（utf8mb4），由后端启动时 Flyway 依次执行 V1+V2。
- **既有库升级**：旧版部署库启动新版后端时，Flyway 以 `baseline-version=1` 记录基线（不重放 V1）并执行 V2+ 增量；已是最新结构时 V2 为无操作。升级前必须备份（见 §5 与 `docs/operations/backup-restore.md`）；升级步骤、失败恢复、验证记录与账号权限以 [../docs/operations/database-migration.md](../docs/operations/database-migration.md)、`deploy/shared/mariadb/README.md`、`deploy/lxc-multi-ct/ct-mariadb/README.md` 与 [../docs/adr/0002-schema-authority-and-migrations.md](../docs/adr/0002-schema-authority-and-migrations.md) 为准。
- **账号权限**：Flyway 需要 DDL 与 `EVENT` 权限（V1/V2 会创建事件）。`docker-single` 的 `MARIADB_USER` 被授予业务库全部权限，可直接迁移；LXC 可按 B07 建议拆分“迁移账号（DDL/EVENT）+ 运行账号（DML）”，不要长期用 root 作为应用账号。
- **禁止**直接对生产库执行临时 DDL 或手工修补汇总表；`FLYWAY_ENABLED=false` 仅限排障/特殊迁移（需自行确保 Schema 已迁移到位）。
- `src/main/resources/db/sql.sql`、`testSql.sql`、`sqlScheduler*.sql`、`db/devDataTransfer/*.sql` 为历史脚本/手工迁移（已标注废弃/归档），**不再作为新环境初始化依据**，不要据此建库。
- 修改 Schema 后必须同步：新增 `src/main/resources/db/migration/V{N}__*.sql`（已发布迁移不可改）、权威 `01-schema.sql`（shared 与 LXC 副本）、测试夹具、`docs/operations/database-migration.md` 与备份/恢复说明，并在旧版 schema 副本上演练升级。
- **验证与同步检查**：应用启动后 `gameeval` 共 **21** 张表（20 张业务表 + `flyway_schema_history`，历史表含 `1 BASELINE` 与 `2 SQL`；仅导入 schema 未启动时为 20）；事件 `update_project_status` 存在且 `@@event_scheduler=1`。权威 schema / LXC 副本 / Flyway V1 的一致性检查：`./deploy/shared/mariadb/check-schema-sync.sh`（2026-12-23 实测 `Schema sync check PASSED`）。 CI（`.github/workflows/ci.yml`）已接入该检查（初始化测试库前运行）。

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
4. **B07 Schema/迁移（Flyway）**：Flyway 默认在应用启动时运行（`FLYWAY_ENABLED` 可临时关闭）；`docker-single` 仍由 MariaDB initdb 导入 `01-schema.sql`，随后 Flyway baseline V1 + 幂等 V2；LXC 可选择导入 schema 或空库交由 Flyway V1+V2。迁移/失败恢复/权限细节与验证记录以 [../docs/operations/database-migration.md](../docs/operations/database-migration.md)、`deploy/shared/mariadb/README.md`、`deploy/lxc-multi-ct/ct-mariadb/README.md` 与 ADR-0002 为准；若后续 compose 的数据库初始化方式调整（例如完全由 Flyway 接管），同步更新本目录下各 README。
5. **应用数据库账号权限**：Flyway 由应用启动执行时，应用账号需要相应 DDL/`EVENT` 权限；docker-single 的 `MARIADB_USER` 已具备业务库全部权限；LXC 建议按 B07 的迁移账号/运行账号拆分建议配置，不要长期使用 root。

## 7. 监控与排障入口

- 容器状态：`docker compose ps`（`docker-single` 目录）或 `docker ps`（LXC 的 CT-APP）。
- 日志：`docker compose logs -f backend`、`docker compose logs -f mariadb`、`docker compose logs -f redis`。
- 应用监控（需 `super_admin` 登录）：`GET /admin/monitor/health`、`/admin/monitor/dashboard`、`/admin/monitor/datasource`、`/admin/monitor/redis`、`/admin/monitor/logs`；SSE：`/admin/monitor/stream?accessToken=<accessToken>`（仅该路径允许查询参数令牌）。
- 健康检查：MariaDB/Redis 由 Compose healthcheck 保障；`backend` 依赖 `mariadb` 健康 + `redis-init` 成功完成后启动。`/actuator/health` 受 `ROLE_super_admin` 保护。

## 评分标准草稿（P0）

默认关闭。Docker 和 LXC 的后端 Compose 使用相同的环境变量，见对应的 `.env.example`。仅在数据范围、模型服务和预算已经获批后启用。前端不配置模型地址、凭据或密钥。测试只用合成简述和本机模拟的模型服务。

| 变量 | 生效条件 |
| --- | --- |
| `AI_ENABLED`、`AI_RUBRIC_ENABLED` | 两者均为 true 才能生成和调整。报告与作品预审未开放 |
| `AI_ENDPOINT` | 完整 HTTPS Chat Completions 地址，须支持结构化 JSON Schema。仅本机回环允许 HTTP，不跟随重定向 |
| `AI_PROVIDER`、`AI_MODEL` | 只用于识别的供应商代号（默认 openai-compatible）及实际模型名。两者写入运行审计 |
| `AI_API_KEY` | 仅在后端运行时注入。禁止提交环境文件、输出解析后的容器配置或记录上游请求 |
| `AI_DAILY_TOKENS`、`AI_REQUESTS_PER_MINUTE` | 整个草稿功能按上海自然日的 token 上限、单用户每自然分钟调用上限。默认 0，不允许外呼 |
| `AI_MAX_OUTPUT_TOKENS`、`AI_TIMEOUT_SECONDS` | 每次输出默认 4096，允许 1–32768。同步生成含一次修复，共用 1–25 秒时限，默认 25 秒。反向代理读超时须留出余量 |

每次首调和修复都预留请求 JSON 的 UTF-8 字节数加 1024 余量及最大输出 token，按实际用量结算。该上界按字节分词模型估算，需先与获准供应商的实际计量核对。用量缺失、总量矛盾、结算失败或请求结果未知时保留占用，以调用明细的 UNKNOWN 状态人工核查，不自动补发。仅在收到完整候选正文且草稿校验失败时允许一次修复。错误体、缺失候选或截断不触发修复。若截断响应附有一致的用量，按实际值结算并返回 503。关闭能力后仍会清理超时租约。不得把本地估算当成供应商硬性账单上限。

每个实例最多同时执行 20 个同步生成请求。不排队，饱和时返回 503。连接池等待、预留、外呼、结算和成功写回共用剩余时限，其中预留 100 毫秒供收尾及返回错误。预留超时回滚两个额度桶。预留提交后若能确认尚未发送，标记 NOT_SENT 并退回对应分钟及当日额度。超时后不再调用供应商或交付草稿。失败收尾的 SQL 使用单独的 1 秒上限，调用方不等待超出请求时限的清理。收尾失败由到期租约兜底，未能确认的计量仍需人工核对。

停用时关闭对应开关并滚动重启后端。配置按实例启动时读取，重启前先停止该入口的新流量并等在途请求结束。验证 `GET /ai/capabilities` 返回禁用，人工标准读写与分档继续可用。保留 V3/V4 和审计数据，按[备份恢复手册](../docs/operations/backup-restore.md)处理版本回退。
