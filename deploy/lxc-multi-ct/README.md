# LXC multi-CT deployment

推荐的生产拆分：3 个 CT（容器），将数据库、Redis 与后端应用分别隔离：

1. `CT-DB`：仅 MariaDB 11.4（原生安装）
2. `CT-REDIS`：仅 Redis 7（原生安装）
3. `CT-APP`：仅后端（Docker Compose 运行 `backend` 单个容器）

拆分原因：数据库、Redis、应用三者的 IO/内存/升级节奏不同，独立 CT 便于备份、扩容与故障隔离。生产不建议把 MariaDB 与 backend 合并在同一 CT（极低流量场景除外）；如资源紧张，可将 Redis 合并进 `CT-APP`，但不要把 MariaDB 与应用合并。

> 相关文档：架构 [../../ARCHITECTURE.md](../../ARCHITECTURE.md)；部署总览 [../README.md](../README.md)；备份/恢复与 Redis 持久化 [../../docs/operations/backup-restore.md](../../docs/operations/backup-restore.md)；Schema/迁移 [../../docs/operations/database-migration.md](../../docs/operations/database-migration.md) 与 `ct-mariadb/README.md`（B07 #31 交付）；共享资产 [../shared/README.md](../shared/README.md)；本目录内 `ct-backend/docker-compose.yml` 与 `ct-backend/.env.example` 为后端唯一 Compose 配置。

评分标准生成功能默认关闭。后端的模型配置、额度和停用流程见[部署总览](../README.md)。仅修改本部署对应的后端环境文件。


## 1. 建议资源基线

| CT | 角色 | 建议规格 | 说明 |
|---|---|---|---|
| `CT-DB` | MariaDB 11.4 | 2 vCPU、4–8 GB RAM、SSD 磁盘 | 数据目录/备份目录分盘；开启事件调度器；仅允许 `CT-APP` 访问 3306 |
| `CT-REDIS` | Redis 7 | 1 vCPU、1–2 GB RAM | AOF+RDB，数据目录持久化；仅允许 `CT-APP` 访问 6379 |
| `CT-APP` | backend 容器 | 2 vCPU、2–4 GB RAM | 仅暴露后端端口给反向代理；构建/运行 Docker；不落业务数据 |

网络与时间：三台 CT 需网络互通；`CT-APP` 能访问 `CT-DB:3306`、`CT-REDIS:6379`；用防火墙/安全组限制 `CT-DB`、`CT-REDIS` 仅接受 `CT-APP` 来源；三台 CT 配置 NTP 时间同步（事件调度、令牌过期、统计时间均依赖时钟）。

## 2. CT-DB（MariaDB 11.4）

### 2.1 安装与配置

按 CT 的系统发行版安装 MariaDB 11.4（官方仓库或发行版包；确认 `mariadb --version` 为 11.4.x）。编辑配置（路径以发行版为准，如 `/etc/mysql/mariadb.conf.d/99-gameeval.cnf`）：

```ini
[mysqld]
bind-address = 10.10.10.11
character-set-server = utf8mb4
collation-server = utf8mb4_unicode_ci
event_scheduler = ON
```

> `event_scheduler = ON` 必须写入配置文件并重启 MariaDB：权威 schema 与 Flyway V1/V2 只创建事件 `update_project_status`，**不执行** `SET GLOBAL event_scheduler`（`SET GLOBAL` 需 SUPER 权限且重启即失效，仅可临时手工使用）；未开启调度器时事件不会自动执行。应用内 `CacheMaintenanceScheduler` 也会定时纠偏状态，但不能替代事件。

重启并验证：

```bash
systemctl restart mariadb
mariadb -uroot -p -e "SELECT @@version, @@event_scheduler, @@character_set_server, @@collation_server, @@bind_address;"
```

### 2.2 初始化 Schema

- **全新安装**：导入 `ct-mariadb/01-schema.sql`（与 `../shared/mariadb/01-schema.sql` 内容一致，权威来源）：
  ```bash
  mariadb -uroot -p < ct-mariadb/01-schema.sql
  ```
  脚本会创建 `gameeval` 库、表、索引/外键、菜单种子与事件 `update_project_status`（`--events`/迁移均要求事件被创建；账号需具备 `gameeval.*` 上 DDL 与 `EVENT` 权限，**不需要 SUPER**）。脚本不执行 `SET GLOBAL`；事件调度器按 §2.1 通过配置文件 `event_scheduler=ON` 开启。
- **B07（#31）迁移机制与启动行为**：后端引入 Flyway 11.8.2，`spring.flyway.enabled=${FLYWAY_ENABLED:true}`、`baseline-on-migrate=true`、`baseline-version=1`。当前迁移链为 V1–V8，文件位于 `src/main/resources/db/migration/`。两条初始化路径如下。
  - **路径 A（沿用当前手工导入）**：先执行 `mariadb -uroot -p < ct-mariadb/01-schema.sql` 建好权威结构，再启动后端；Flyway 检测到非空 schema 后记录基线 V1，并执行幂等的 V2–V8。
  - **路径 B（空库交由 Flyway）**：只创建 `gameeval` 库（`utf8mb4`/`utf8mb4_unicode_ci`）并授权，启动后端时由 Flyway 依次执行 V1–V8；应用（迁移）账号需具备 DDL 与 `EVENT` 权限。
  - 升级既有旧库：先备份，再启动新版后端（或按迁移文档执行），Flyway 按版本执行增量；升级步骤、失败恢复与验证记录以 `docs/operations/database-migration.md` 与 `ct-mariadb/README.md` 为准。`FLYWAY_ENABLED=false` 仅排障/特殊迁移使用，正常发布保持 `true`。
- `ct-mariadb/01-schema.sql` 与 `../shared/mariadb/01-schema.sql` 必须保持一致（修改时同步，B07 会校验）；历史脚本 `src/main/resources/db/sql.sql`、`testSql.sql`、`sqlScheduler*.sql`、`devDataTransfer/*.sql` 不再作为新环境初始化来源。

验证：

```bash
mariadb -uroot -p -e "
  USE gameeval;
  SELECT COUNT(*) AS tables_in_gameeval FROM information_schema.tables WHERE table_schema='gameeval';
  SELECT installed_rank, version, description, type, success FROM flyway_schema_history ORDER BY installed_rank;
  SHOW EVENTS;
  SELECT EVENT_NAME, STATUS, INTERVAL_VALUE, INTERVAL_FIELD FROM information_schema.EVENTS WHERE EVENT_SCHEMA='gameeval';
  SELECT @@event_scheduler;"
```

预期：仅导入 schema 尚未启动应用时 `tables_in_gameeval=28`；后端启动后为 **29**（28 张业务表及 `flyway_schema_history`，历史表含 V1 与 V2–V8 成功记录）；事件存在且 `@@event_scheduler=1`。

### 2.3 应用账号（最小权限）

```sql
-- 示例：密码通过密钥管理/环境变量注入，不要写入仓库
CREATE USER 'gameeval'@'10.10.10.%' IDENTIFIED BY '<strong_db_password>';

-- 运行时最小权限（DML）
GRANT SELECT, INSERT, UPDATE, DELETE ON gameeval.* TO 'gameeval'@'10.10.10.%';

-- Flyway 默认在后端启动时执行（B07 方案），因此应用账号还需在 gameeval.* 上的 DDL/事件权限，例如：
-- GRANT CREATE, ALTER, DROP, INDEX, REFERENCES, CREATE VIEW, TRIGGER, EVENT ON gameeval.* TO 'gameeval'@'10.10.10.%';
-- 若采用“迁移账号（DDL/EVENT）+ 运行账号（DML）”拆分（更小权限），请按 docs/operations/database-migration.md 执行：
--   迁移由独立账号在升级步骤/启动前执行，运行账号仅保留 SELECT, INSERT, UPDATE, DELETE，并在升级时 FLYWAY_ENABLED=false 由迁移账号先行迁移。
-- 权限拆分与最终建议以 docs/operations/database-migration.md 与 ct-mariadb/README.md 为准。

FLUSH PRIVILEGES;
```

> 当前 `ct-backend` 的 `.env` 中 `DB_USER`/`DB_PASSWORD` 即此应用账号；`DB_ROOT_PASSWORD` 不在 LXC 后端 Compose 中使用。不要使用 root 作为应用运行账号。授予 DDL 权限前，请确认 B07 的迁移执行方式（见迁移文档）。

### 2.4 备份

`CT-DB` 每日逻辑备份（详见 `docs/operations/backup-restore.md` §3；使用 `--defaults-extra-file` 避免密码进入命令行）：

```bash
mariadb-dump --defaults-extra-file=/root/.backup-my.cnf \
  --single-transaction --quick --routines --events --triggers --hex-blob \
  --default-character-set=utf8mb4 --add-drop-database --databases gameeval \
  | gzip > /data/backup/mariadb/gameeval_$(date +%Y%m%d_%H%M%S).sql.gz
```

备份文件须校验（`gzip -t`、`sha256sum`、`Dump completed`）并复制到异机/离线存储；备份目录权限 700；恢复前停止 `CT-APP` 的后端容器，恢复后校验事件/行数/`mariadb-check` 并清理 Redis（见备份手册 §4–§5）。

## 3. CT-REDIS（Redis 7）

### 3.1 安装与配置

安装 Redis 7（确认 `redis-server --version`）。使用 `ct-redis/redis.conf`（与 `../shared/redis/redis.conf` 内容一致）：

- `appendonly yes`、`appendfsync everysec`（AOF，最多约 1 秒数据窗口）
- RDB：`save 900 1`、`save 300 10`、`save 60 10000`
- `dir /data`

按实际环境调整 `dir`（如 `/var/lib/redis` 或独立数据盘挂载点）、`bind`（仅内网/回环地址，如 `10.10.10.12`）与 `requirepass`（或通过服务启动参数/受保护配置注入强口令，不要提交真实口令）。示例：

```ini
# /etc/redis/redis.conf 中合并/覆盖 ct-redis/redis.conf 的关键项
bind 10.10.10.12
protected-mode yes
port 6379
dir /var/lib/redis
appendonly yes
appendfsync everysec
save 900 1
save 300 10
save 60 10000
requirepass <strong_redis_password>
```

启用并启动服务（`systemctl enable --now redis-server` 或按发行版）；确认数据目录属主为 redis 用户、权限正确；仅允许 `CT-APP` 访问 6379。

### 3.2 初始化

`ct-redis/redis-init.sh` 会等待 Redis 可达，写入 `system:bootstrap:timestamp`；仅当 `APP_REDIS_USER_PASSWORD` 非空时创建 ACL 用户（可选）。在后端启动前执行一次：

```bash
REDIS_HOST=10.10.10.12 REDIS_PORT=6379 REDIS_PASSWORD='<strong_redis_password>' \
APP_REDIS_USER=gameeval APP_REDIS_USER_PASSWORD='' \
sh ct-redis/redis-init.sh
```

说明：

- 后端当前使用默认用户 + `REDIS_PASSWORD` 认证，**不消费** `APP_REDIS_USER` ACL 用户；保持 `APP_REDIS_USER_PASSWORD` 为空即可。
- ACL 用户通过 `ACL SETUSER` 运行时创建，不随 RDB/AOF 持久化；Redis 重启后若使用了 ACL 用户需重新执行初始化（或配置 `aclfile`）。
- 验证持久化配置与状态：

```bash
redis-cli -h 10.10.10.12 -a '<strong_redis_password>' --no-auth-warning CONFIG GET appendonly save dir
redis-cli -h 10.10.10.12 -a '<strong_redis_password>' --no-auth-warning INFO persistence | grep -E '^(loading|rdb_last_bgsave_status|aof_enabled|aof_last_write_status):'
```

### 3.3 Redis 数据与恢复

- Redis 仅存运行态数据（会话/刷新令牌/黑名单/tokenVersion/在线索引/缓存/路由缓存/重算任务状态），**不是业务数据权威来源**；丢失仅导致全部用户重新登录与缓存重建，不影响 MariaDB 业务数据。
- 保留登录态/减少重建可按 `docs/operations/backup-restore.md` §5 执行 `BGSAVE` → 停 Redis → 复制数据目录（`dump.rdb` + `appendonlydir/`，成对保存）；恢复时停止后端与 Redis → 替换数据目录 → 启动 Redis → 验证 → 启动后端。
- **数据库恢复后必须清理应用 Redis DB**（`redis-cli -n <db> FLUSHDB`，禁止 `FLUSHALL`；确认 Redis 为应用专用实例/DB），避免旧会话/缓存与回滚后的数据不一致。

## 4. CT-APP（后端 Docker Compose）

前置：安装 Docker Engine 与 Compose v2；确保 `CT-APP` 可访问 `CT-DB:3306` 与 `CT-REDIS:6379`。

### 4.1 配置

```bash
cd ct-backend
cp .env.example .env
chmod 600 .env
```

编辑 `.env`：

- `DB_HOST=10.10.10.11`、`DB_PORT=3306`、`DB_NAME=gameeval`、`DB_USER=gameeval`、`DB_PASSWORD=<strong_db_password>`（与 CT-DB 应用账号一致）
- `REDIS_HOST=10.10.10.12`、`REDIS_PORT=6379`、`REDIS_PASSWORD=<strong_redis_password>`、`REDIS_DATABASE=0`
- `JWT_SECRET=<≥32 字节强随机>`、`JWT_ISSUER=gameeval`
- `APP_ADMIN_INIT_*`：初始管理员（仅 `sys_user` 为空时创建）；推荐 `APP_ADMIN_INIT_PASSWORD_HASH`（BCrypt）；生产替换示例哈希（对应 `admin123`）并在初始化后关闭 `APP_ADMIN_INIT_ENABLED`
- `APP_CORS_ALLOWED_ORIGINS=<实际前端来源，逗号分隔>`（compose 已透传；生产禁止 `*`；未设置时会使用代码默认来源，可能不符合生产）
- `APP_SECURITY_TRUSTED_PROXIES=<可信代理 IP/CIDR>`（compose 已透传；默认 `127.0.0.0/8,::1/128,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16` 回环+私网，适配本模板 nginx；仅直连对端属于可信代理时才读取 `X-Forwarded-For`/`X-Real-IP`；若 CT-APP backend 端口可被不可信内网客户端直达，收窄为仅 nginx 地址/网段）
- `APP_CACHE_*`、`APP_TIME_ZONE`、`APP_STATISTICS_SUMMARY_BACKFILL_ENABLED`：缓存调度/时区/首次汇总回填（compose 已透传，按需调整）
- `AI_*` 的变量、限额和停用收尾见 [AI 部署说明](../README.md#ai-评分辅助)。草稿和统计报告均默认关闭。
- `FLYWAY_ENABLED`：Flyway 启动迁移开关，默认 `true`；仅排障/特殊迁移设为 `false`（关闭后不会自动升级 Schema，需自行确保已迁移）
- `OPENAPI_ENABLED`：OpenAPI 契约与 Swagger UI 开关，默认 `true`（仅 `super_admin` 可访问 `/v3/api-docs`、`/swagger-ui/**`）；生产不需要在线文档时设为 `false`（404）；compose 与 `.env.example` 已透传
- `AUTH_REFRESH_COOKIE_*`：默认 `Path=/api/v1/auth/refresh`、`HttpOnly=true`、`Secure=true`、`SameSite=None`；如后端以根路径直连暴露，改为 `/auth/refresh`；纯 HTTP 需评估并建议统一 HTTPS
- `FILE_RECEIPT_SECRET`（≥32 字符，与 upload-bff 一致）、`FILE_RECEIPT_ISSUER`、`FILE_RECEIPT_AUDIENCE`：上传回执校验；compose 已透传
- `UPLOAD_DIR`：宿主机上传目录，默认 `/var/lib/gameeval/uploads`，compose 只读挂载到后端容器 `/uploads`；下载或评分读取本地作业时须与 upload-bff 的存储一致。切换 [S3](../rustfs/README.md) 后保留历史挂载。`AI_SUBMISSION_UPLOAD_DIR` 默认 `/uploads`，作业 AI 评分相关配置见 [AI 部署说明](../README.md#ai-评分辅助)
- `APP_VERSION`、`APP_MONITOR_*`、`IP2REGION_XDB_PATHS`（默认 v4+v6 classpath 资源）

> 若使用 `ct-backend/docker-compose.yml` 部署，请确认其中 `environment` 已覆盖你依赖的变量（本模板已透传 `FLYWAY_ENABLED`、`OPENAPI_ENABLED`、`APP_CACHE_*`、`APP_TIME_ZONE`、`APP_CORS_ALLOWED_ORIGINS`、`APP_SECURITY_TRUSTED_PROXIES`、`APP_STATISTICS_SUMMARY_BACKFILL_ENABLED`、`FILE_RECEIPT_*` 等）；`.env` 中的变量只有被 compose 的 `environment` 引用才会进入容器。修改 `.env` 后需 `docker compose up -d backend` 重建容器（`restart` 不应用新环境变量）。

### 4.2 启动与验证

```bash
cd ct-backend
docker compose --env-file .env up -d --build
docker compose ps
docker compose logs -f backend
```

> 注意：`ct-backend/docker-compose.yml` 的构建上下文是仓库根目录（`../../..`），因此需在包含完整仓库（`deploy/lxc-multi-ct/ct-backend` 上层）的目录中执行；若只拷贝了 `ct-backend` 目录，请改为在 `CT-APP` 上放置完整仓库或调整构建上下文/Dockerfile 路径。`application-lxc.yml` 以只读 bind mount 挂载到 `/app/config/`，修改后 `docker compose restart backend` 生效。

验证：

```bash
# 容器状态与日志
docker compose ps && docker compose logs --tail=100 backend

# 从 CT-APP 验证依赖连通（示例）
docker run --rm --network host redis:7-alpine redis-cli -h 10.10.10.12 -a '<strong_redis_password>' --no-auth-warning PING
```

再从**隔离的测试/管理客户端**（不要在 CT-APP 上随意写业务数据）验证：登录 `POST /auth/login`、`GET /auth/me`、`GET /auth/routes`、`GET /admin/monitor/health`（super_admin）；确认 `application-lxc.yml` 的 `spring.datasource`/`redis` 与 `.env` 对应、日志无连接/鉴权错误。数据库/事件验证在 CT-DB 上执行（见 §2.2）。

### 4.3 升级与回退

- 升级前：CT-DB 备份并校验、记录当前 `gameeval-backend` 镜像 tag（`docker tag gameeval-backend:latest gameeval-backend:rollback`）、阅读 B07 迁移说明。
- 升级：更新代码/配置 → 执行 Schema 迁移（B07/Flyway，先备份）→ `docker compose up -d --build backend` → 只读冒烟 + 日志检查。
- 回退：停止后端 → 切回旧镜像（重新 tag 或使用带版本 tag 的镜像）→ 若旧代码与当前 Schema 不兼容，恢复升级前数据库备份并清理 CT-REDIS 应用 DB → 启动并验证。**代码回退不会回滚数据库**；数据丢失窗口与外部文件（upload-bff）一致性见 `docs/operations/backup-restore.md` §6。

### 4.4 备份/恢复时的协同

- 备份：在 CT-DB 执行逻辑备份（§2.4）；Redis 快照按需在 CT-REDIS 执行（手册 §5）。
- 恢复：先 `docker stop gameeval-backend`（CT-APP）→ CT-DB 恢复并校验 → 清理 CT-REDIS 应用 DB（`FLUSHDB`，仅应用专用 DB）→ `docker start gameeval-backend`（或 `docker compose up -d backend`）→ 验证登录/只读接口/监控健康。完整步骤与注意事项见 `docs/operations/backup-restore.md` §4–§5。

## 5. 可选紧凑模式

资源紧张时可将 Redis 合并进 `CT-APP`（在 CT-APP 内运行 Redis 容器/进程），MariaDB 保持独立 CT。生产不建议把 MariaDB 与 backend 合并；如必须合并，需接受备份/恢复/升级互相影响、资源争用与故障域扩大等风险，并确保数据目录与备份独立。

## 6. 安全与运维基线

- `CT-DB`、`CT-REDIS` 仅监听内网地址并被防火墙限制为仅 `CT-APP` 可访问；不要把 3306/6379 暴露到公网。
- 所有口令、JWT 密钥、回执密钥使用强随机值并通过 `.env`（600）/密钥管理注入；不提交 `.env`、备份、真实凭据。
- 应用使用最小权限账号；不要用 root 运行后端；按 B07 迁移权限建议配置（必要时拆分迁移账号）。
- `application-lxc.yml` 只读挂载；修改后重启；`.env` 修改后重建容器。
- 事件调度器持久化（`event_scheduler=ON`）；定期检查 `SHOW EVENTS` 与 `@@event_scheduler`。
- 定期备份并执行隔离恢复演练；恢复后清理 Redis；记录变更与回滚点。
- 监控：`/admin/monitor/health`、`/admin/monitor/dashboard`、`/admin/monitor/redis`、`/admin/monitor/datasource`、`/admin/monitor/logs`（均需 super_admin）；SSE `/admin/monitor/stream?accessToken=<token>`；容器日志 `docker compose logs`。

## 7. 已知限制与验证记录

- **安全基线（B05，详见 [docs/security/rbac-matrix.md](../../docs/security/rbac-matrix.md)）**：`APP_CORS_ALLOWED_ORIGINS` 禁止 `*`；`APP_SECURITY_TRUSTED_PROXIES` 默认回环+私网，仅可信代理的 `X-Forwarded-For`/`X-Real-IP` 生效（后端被不可信内网直达时收窄为 nginx 地址）；`/admin/menus/**`、`/admin/monitor/**`、`/actuator/**` 仅 `super_admin`；`admin` 不可操作 `super_admin` 账号/会话；refresh 严格单次轮换（前端串行化）；仅 `/admin/monitor/stream` 接受 `?accessToken=`（代理访问日志脱敏）；`JWT_SECRET`/`FILE_RECEIPT_SECRET` 生产必须覆盖占位值。
- **已知问题/接受风险（未修复）**：`endProject`/状态纠偏 `end_date` 冲突、登录/刷新无限流、CORS `*`、SSE 查询参数令牌、严格 refresh 并发重登、服务层直调残留、非 `normal` 提交等，完整清单见 rbac-matrix §10–§11。

- **B07（#31）**：`ct-mariadb/01-schema.sql` 已与 `shared/mariadb/01-schema.sql` 保持一致（28 张业务表及事件）；Flyway 默认在应用启动时运行，初始化/升级步骤、失败恢复与账号权限以 `docs/operations/database-migration.md` 与 `ct-mariadb/README.md` 为准；如有差异以 B07 操作文档/ADR-0002 为准。
- 2026-12-23 验证：以 `.env.example` 副本作为临时 env 执行
  `docker compose --env-file <tmp> -f deploy/lxc-multi-ct/ct-backend/docker-compose.yml config` → 配置校验通过（0 warning，YAML 有效，`version` 字段已移除）；渲染结果显示 backend 环境已注入 `FLYWAY_ENABLED`、`APP_CACHE_*`、`APP_CORS_ALLOWED_ORIGINS`、`APP_SECURITY_TRUSTED_PROXIES`（`127.0.0.0/8,::1/128,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16`）、`APP_TIME_ZONE`、`FILE_RECEIPT_SECRET/ISSUER/AUDIENCE`、`APP_STATISTICS_SUMMARY_BACKFILL_ENABLED`、`JWT_*`、`AUTH_REFRESH_COOKIE_*`、`DB_*`、`REDIS_*`、`APP_ADMIN_INIT_*`。**未启动生产容器，也未在 LXC 上实测**；CT-DB/CT-REDIS 步骤需在预生产验证后用于生产。
- 当前 `ct-backend/.env.example` 中 `IP2REGION_XDB_PATHS` 已定义；`ct-backend/docker-compose.yml` 无 `env_file`，`.env` 仅作 Compose 变量插值，未在 `environment` 列出的变量不会进入容器。
