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

- **权威来源**：`shared/mariadb/01-schema.sql`（26 张业务表 + 索引/外键 + 菜单/角色菜单种子 + 事件 `update_project_status`）为全新安装权威 Schema；`lxc-multi-ct/ct-mariadb/01-schema.sql` 为同步副本（实测 `diff` 为空，修改时需保持同步）。
- **Flyway 版本化迁移（默认启用）**：`pom.xml` 引入 Flyway 11.8.2（`flyway-core` + `flyway-mysql`，覆盖 Spring Boot 管理的 9.22.3 以支持 MariaDB 11.4）；`application.yml` 配置 `spring.flyway.enabled=${FLYWAY_ENABLED:true}`、`locations=classpath:db/migration`、`baseline-on-migrate=true`、`baseline-version=1`、`validate-on-migrate=true`、`clean-disabled=true`。迁移链从 V1 空库基线开始。V2 补齐旧部署结构，V3 新增 AI 审计与预算，V4 加入可空评分分档，V5 新增统计报告表和运行租约字段，V6 新增互评名单与成员两表。
- **全新安装**：
  - `docker-single`：MariaDB 首次启动（数据目录为空）由 initdb 导入 `shared/mariadb/01-schema.sql`；后端启动时 Flyway 记录基线 V1，再执行幂等的 V2–V6。
  - LXC：可手工导入 `lxc-multi-ct/ct-mariadb/01-schema.sql` 后启动后端（同样记录 V1 基线并执行 V2–V6）；或仅创建空库 `gameeval`（utf8mb4），由后端启动时 Flyway 依次执行 V1–V6。
- **既有库升级**：旧版部署库启动新版后端时，Flyway 以 `baseline-version=1` 记录基线（不重放 V1）并执行待迁移版本；已迁移至 V5 的库仅追加 V6。升级前必须备份（见 §5 与 `docs/operations/backup-restore.md`）；升级步骤、失败恢复、验证记录与账号权限以 [../docs/operations/database-migration.md](../docs/operations/database-migration.md)、`deploy/shared/mariadb/README.md`、`deploy/lxc-multi-ct/ct-mariadb/README.md` 与 [../docs/adr/0002-schema-authority-and-migrations.md](../docs/adr/0002-schema-authority-and-migrations.md) 为准。
- **账号权限**：Flyway 需要 DDL 与 `EVENT` 权限（V1/V2 会创建事件）。`docker-single` 的 `MARIADB_USER` 被授予业务库全部权限，可直接迁移；LXC 可按 B07 建议拆分“迁移账号（DDL/EVENT）+ 运行账号（DML）”，不要长期用 root 作为应用账号。
- **禁止**直接对生产库执行临时 DDL 或手工修补汇总表；`FLYWAY_ENABLED=false` 仅限排障/特殊迁移（需自行确保 Schema 已迁移到位）。
- `src/main/resources/db/sql.sql`、`testSql.sql`、`sqlScheduler*.sql`、`db/devDataTransfer/*.sql` 为历史脚本/手工迁移（已标注废弃/归档），**不再作为新环境初始化依据**，不要据此建库。
- 修改 Schema 后必须同步：新增 `src/main/resources/db/migration/V{N}__*.sql`（已发布迁移不可改）、权威 `01-schema.sql`（shared 与 LXC 副本）、测试夹具、`docs/operations/database-migration.md` 与备份/恢复说明，并在旧版 schema 副本上演练升级。
- **验证与同步检查**：应用启动后 `gameeval` 共 **27** 张表（26 张业务表及 `flyway_schema_history`，历史表含 V1 与 V2–V6 成功记录；仅导入 schema 未启动时为 26）；事件 `update_project_status` 存在且 `@@event_scheduler=1`。权威 schema、LXC 副本与 Flyway 迁移的一致性检查使用 `./deploy/shared/mariadb/check-schema-sync.sh`。 CI（`.github/workflows/ci.yml`）已接入该检查（初始化测试库前运行）。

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
4. **B07 Schema/迁移（Flyway）**：Flyway 默认在应用启动时运行（`FLYWAY_ENABLED` 可临时关闭）；`docker-single` 仍由 MariaDB initdb 导入 `01-schema.sql`，随后 Flyway 记录 V1 基线并执行 V2–V6；LXC 可选择导入 schema 或空库交由 Flyway 执行 V1–V6。迁移/失败恢复/权限细节与验证记录以 [../docs/operations/database-migration.md](../docs/operations/database-migration.md)、`deploy/shared/mariadb/README.md`、`deploy/lxc-multi-ct/ct-mariadb/README.md` 与 ADR-0002 为准；若后续 compose 的数据库初始化方式调整（例如完全由 Flyway 接管），同步更新本目录下各 README。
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
| `AI_REPORT_WORKER_ENABLED` | 默认 `true`，控制该实例是否领取任务。API 能力由功能开关和配置决定，启用报告时至少要有一个实例运行工作线程 |
| `AI_REPORT_WORKERS` | 每实例工作线程数，默认 2，允许 1–16 |
| `AI_REPORT_QUEUE_LIMIT` | 全局排队上限，仅计待领取报告。默认 100，允许 1–10000，队列满时拒绝新任务 |
| `AI_REPORT_LEASE_SECONDS` | 默认 60，下限为 `AI_TIMEOUT_SECONDS + 5`，上限 600 |
| `AI_ENDPOINT` | 默认空。仅接受精确地址 `https://api.deepseek.com/chat/completions`。不允许自建中转、回环地址、其他路径、查询参数或重定向 |
| `AI_PROVIDER`、`AI_MODEL` | 供应商固定为 `deepseek`（默认）。模型默认空，须明确选用 `deepseek-flash` 或 `deepseek-v4-pro`。两者写入运行审计 |
| `AI_API_KEY` | 仅在后端运行时注入。禁止提交环境文件、输出解析后的容器配置或记录上游请求 |
| `AI_DAILY_TOKENS`、`AI_REPORT_DAILY_TOKENS` | 草稿与报告各自按上海自然日计量的全局 token 上限。均默认 0 |
| `AI_REQUESTS_PER_MINUTE` | 共享同一个限额值，草稿与报告按功能分别计单用户每自然分钟调用次数。默认 0 |
| `AI_MAX_OUTPUT_TOKENS`、`AI_TIMEOUT_SECONDS` | 每次输出默认 4096，允许 1–32768。同次生成的首调和一次可能的修复共用 1–25 秒，默认 25 秒。同步草稿的代理读超时须留出余量 |

### DeepSeek 接入与升级

按 [DeepSeek 官方说明](https://api-docs.deepseek.com/zh-cn/api/create-chat-completion) 使用非流式 Chat Completions。草稿、调整和报告都显式关闭思考模式，使用 `json_object`。系统消息包含输出结构，服务端仍校验草稿业务规则或报告候选键。只接收正常结束的非空正文。输出被截断、只有空白或只含推理内容时不交付、不修复，仍核算已消耗的用量。

1. 先停止受理新任务，等待旧任务完成，核对未结算用量。所有实例统一升级，保留旧审计与报告。提示词版本更新为 `rubric-v2` 和 `report-v2`，结构版本不变。旧任务不自动换模型续跑，勿将已使用的请求标识重用于新任务。
2. 未获授权时保持总开关、功能开关关闭，地址、模型和密钥留空，预算为零。正式启用前按能力确认外发材料、使用人、地区、留存与删除、预算和计量。仅在后端注入专用密钥。不要将旧服务凭据沿用到 DeepSeek。
3. 授权后按表配置地址、模型、分钟限额和对应每日额度，再打开总开关及获准功能开关。检查管理员的 `GET /ai/capabilities`。该查询只反映本地配置及权限，无法验证密钥是否有效或账户额度是否充足。
4. 旧的 `openai-compatible`、其他模型名、非官方地址或缺失配置会关闭两项能力，不尝试备用服务。回滚前关闭全部 AI 功能、撤下密钥并确认停止外呼。手工维护标准和学生互评不依赖此配置。

### 互评截止后的教师复核

合成验证使用每组至少三名有资格的独立评分人。项目状态计算、评分提交和复核共用 `APP_TIME_ZONE`（默认 `Asia/Shanghai`），不再用 JVM 默认时区判断能否交分。升级前核对数据库中的评分起止时间所采用的时区，并确保各实例一致。若原 JVM 与应用时区不同，先核实已有项目的评分窗口。项目评分结束时间按应用时区判断，截止时刻仍可交分，严格晚于该时刻才允许复核。没有定时自动调用。复核统计包含已标记的交分，不等于排名有效样本。交分时没有冻结评分标准版本，仅列出组级总分差异并提示限制。模型只能选取已有匿名事实键。不会向供应商传输姓名、用户或分组标识、作品、单份分数、指标文案及教师信息。

复核采用 `REVIEW` 独立账本，单次同步生成，不自动重试。审计保留操作摘要、来源指纹、版本、状态与计量，不保存正文。启用前单独批准数据范围、额度、审计保留及删除条件。停用时在所有实例关闭 `AI_REVIEW_ENABLED` 并确认 `submissionReview=false`。回退先停用再恢复上个版本，避免在请求处理中切换版本。无需迁移数据库。手工评分、互评及统计正常使用。

### 评分标准草稿

每次首调和修复都预留请求 JSON 的 UTF-8 字节数加 1024 余量及最大输出 token，按实际用量结算。该上界按字节分词模型估算，需先与获准供应商的实际计量核对。用量缺失、总量矛盾、结算失败或请求结果未知时保留占用，以调用明细的 UNKNOWN 状态人工核查，不自动补发。仅在收到完整候选正文且草稿校验失败时允许一次修复。错误体、缺失候选或截断不触发修复。若截断响应附有一致的用量，按实际值结算并返回 503。关闭能力后仍会清理超时租约。不得把本地估算当成供应商硬性账单上限。

每个实例最多同时执行 20 个同步生成请求。不排队，饱和时返回 503。连接池等待、预留、外呼、结算和成功写回共用剩余时限，其中预留 100 毫秒供收尾及返回错误。预留超时回滚两个额度桶。预留提交后若能确认尚未发送，标记 NOT_SENT 并退回对应分钟及当日额度。超时后不再调用供应商或交付草稿。失败收尾的 SQL 使用单独的 1 秒上限，调用方不等待超出请求时限的清理。收尾失败由到期租约兜底，未能确认的计量仍需人工核对。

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
2. 将对应功能开关设为 `false`。若停用全部 AI，再将 `AI_ENABLED` 设为 `false`。在所有实例应用配置并重建容器（Compose 使用 `docker compose up -d backend`）。以管理员验证 `GET /ai/capabilities` 中对应字段为 `false`。停用报告后历史、详情和导出入口也会关闭。
3. 保持新版后端运行以清理遗留任务。禁用报告但保留报告工作线程时，每 60 秒尝试收尾。关闭工作线程也有每分钟一次的超时清理，逐条处理到期至少 15 分钟的任务。检查 `ai_generation_run` 中 `REPORT` 的 `QUEUED`、`RUNNING` 与 `ai_statistics_report` 的 `GENERATING` 是否清零。对 `ai_generation_call` 中的 `UNKNOWN` 仅做人工计量核对，避免重发。
4. 保留 V3–V6 结构和审计数据。涉及恢复旧版产物或数据库时，按[备份恢复手册](../docs/operations/backup-restore.md)确认回退顺序。
