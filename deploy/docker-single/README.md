# Single-host Docker deployment

在单台 Linux 主机上用 Docker Compose 部署 4 个服务：`mariadb`、`redis`、`redis-init`（一次性）、`backend`。本目录为单机部署模板，**不修改 `src/main/resources` 下的开发默认配置**；后端使用挂载的 `backend/application-docker.yml`（容器内 `/app/config/`，profile=`docker`）。

> 相关文档：架构 [../../ARCHITECTURE.md](../../ARCHITECTURE.md)；部署总览 [../README.md](../README.md)；备份/恢复与 Redis 持久化 [../../docs/operations/backup-restore.md](../../docs/operations/backup-restore.md)（演练记录 [backup-restore-drill-2026-12-23.md](../../docs/operations/backup-restore-drill-2026-12-23.md)）；Schema/迁移 [../../docs/operations/database-migration.md](../../docs/operations/database-migration.md)（B07 #31）；共享资产 [../shared/README.md](../shared/README.md)。

评分标准生成功能默认关闭。后端的模型配置、额度和停用流程见[部署总览](../README.md)。仅修改本部署对应的后端环境文件。


## 1. 服务组成

| 服务 | 容器名 / 镜像 | 端口 | 数据/配置 | 说明 |
|---|---|---|---|---|
| `mariadb` | `gameeval-mariadb` / `mariadb:11.4` | 宿主机 `127.0.0.1:13306 → 3306` | `${MARIADB_DATA_DIR:-./data/mariadb}` → `/var/lib/mysql`；`../shared/mariadb/01-schema.sql` → `/docker-entrypoint-initdb.d/01-schema.sql`（只读） | 字符集 `utf8mb4` / `utf8mb4_unicode_ci`；`--event-scheduler=ON`（项目状态事件）；healthcheck 使用 `mariadb-admin ping`；**仅绑定回环地址**，默认不暴露到公网 |
| `redis` | `gameeval-redis` / `redis:7.2-alpine` | 仅内部网络 `6379`（不映射宿主机） | `${REDIS_DATA_DIR:-./data/redis}` → `/data`；`../shared/redis/redis.conf` → `/usr/local/etc/redis/redis.conf`（只读） | `redis-server /usr/local/etc/redis/redis.conf --requirepass "$REDIS_PASSWORD"`；配置启用 AOF（`appendonly yes`、`appendfsync everysec`）+ RDB；healthcheck `redis-cli ping` |
| `redis-init` | `gameeval-redis-init` / `redis:7.2-alpine` | — | `../shared/redis/redis-init.sh` 挂载为 `/bootstrap/redis-init.sh` | 等待 Redis 健康后写入 `system:bootstrap:timestamp`；仅当 `APP_REDIS_USER_PASSWORD` 非空时创建 ACL 用户（可选）；执行完成后退出（`restart: "no"`） |
| `backend` | `gameeval-backend` / `gameeval-backend:latest`（本地构建） | `${BACKEND_PORT:-8080}:8080` | 构建上下文为仓库根目录，Dockerfile 为 `deploy/docker-single/backend/Dockerfile`；挂载 `backend/application-docker.yml` → `/app/config/application-docker.yml` | `SPRING_PROFILES_ACTIVE=docker`、`SPRING_CONFIG_ADDITIONAL_LOCATION=/app/config/`；依赖 `mariadb` 健康 + `redis-init` 成功完成；启动后用 `APP_ADMIN_INIT_*` 在 `sys_user` 为空时初始化管理员 |

网络：`gameeval-net`（bridge），服务间通过服务名 `mariadb`、`redis` 访问；`.env` 中 `DB_HOST=mariadb`、`REDIS_HOST=redis` 与之对应。数据库端口仅映射到宿主机回环 `127.0.0.1:13306`；如需从其他主机访问数据库，请显式修改绑定地址并配置防火墙/VPN/隧道，**不要把 3306/13306 暴露到公网**。

## 2. 前置要求

- Docker Engine 与 Compose v2（`docker compose version` 可用）。
- 建议至少 2 vCPU / 4 GB 内存；为 `${MARIADB_DATA_DIR}`、`${REDIS_DATA_DIR}`、备份目录预留磁盘。
- 可访问的镜像仓库（或提前拉取镜像，见 §4）。
- 开放 `${BACKEND_PORT}`（默认 8080）给前端/反向代理；数据库/Redis 端口保持内网/本机。

## 3. 首次部署

### 3.1 准备 `.env`

```bash
cd deploy/docker-single
cp .env.example .env
chmod 600 .env
# 编辑 .env：以下变量不得保留示例值
```

必须核对/修改的变量（完整列表见 `.env.example` 注释）：

| 变量 | 说明 |
|---|---|
| `DB_ROOT_PASSWORD`、`DB_PASSWORD` | MariaDB root 与应用用户 `DB_USER` 的强随机口令；`DB_USER` 仅用于业务库 |
| `REDIS_PASSWORD` | Redis 强随机口令（`protected-mode yes` + `requirepass`，Redis 不映射宿主机） |
| `JWT_SECRET` | HS256 签名密钥，≥32 字节强随机；示例值仅为占位。修改后所有已签发 Access Token 失效 |
| `APP_ADMIN_INIT_USERNAME`、`APP_ADMIN_INIT_PASSWORD_HASH`（或 `APP_ADMIN_INIT_PASSWORD`） | 初始管理员；**推荐 BCrypt 哈希**（`$2a$/$2b$/$2y$` 开头）；仅当 `sys_user` 为空时创建。`.env.example` 的哈希对应公开示例口令 `admin123`，生产必须替换；初始化完成后建议将 `APP_ADMIN_INIT_ENABLED=false` |
| `APP_CORS_ALLOWED_ORIGINS` | 实际前端来源（逗号分隔，如 `https://gameeval.example.com`）；生产禁止 `*` |
| `APP_SECURITY_TRUSTED_PROXIES` | 可信代理 IP/CIDR（默认 `127.0.0.0/8,::1/128,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16`，回环+私网；compose 已透传）；仅当直连对端属于可信代理时才读取 `X-Forwarded-For`/`X-Real-IP`，后端可被不可信内网直达时收窄为仅反代地址 |
| `AUTH_REFRESH_COOKIE_PATH` | 默认 `/api/v1/auth/refresh`，对应前端/反向代理把 `/api/v1/**` 转发到后端；若直接以根路径访问后端，改为 `/auth/refresh` |
| `AUTH_REFRESH_COOKIE_SECURE`、`AUTH_REFRESH_COOKIE_SAME_SITE` | 默认 `true` + `None`，要求 HTTPS；纯 HTTP 环境需评估后调整（建议统一 HTTPS） |
| `FILE_RECEIPT_SECRET`、`FILE_RECEIPT_ISSUER`、`FILE_RECEIPT_AUDIENCE` | 上传回执校验（与 upload-bff 共享）；`FILE_RECEIPT_SECRET` 必须 ≥32 字符强随机值，生产必须替换；启用作业提交/上传时必填。compose 已透传该变量 |
| `APP_STATISTICS_SUMMARY_BACKFILL_ENABLED` | 首次启动时四张统计汇总表全空是否按项目回填，默认 `true` |
| `TZ`、`APP_TIME_ZONE` | 默认 `Asia/Shanghai`，与业务时间口径一致 |
| `IP2REGION_XDB_PATHS` | 默认同时加载 `classpath:/ip2region/ip2region.xdb` 与 `ip2region_v6.xdb`；自定义路径时设置 |
| `BACKEND_PORT` | 宿主机后端端口，默认 8080 |
| `FLYWAY_ENABLED` | Flyway 启动迁移开关，默认 `true`；仅排障/特殊迁移设为 `false`（关闭后不会自动升级 Schema） |
| `AI_*`、`AI_SUBMISSION_*` | 评分标准草稿、复核、统计报告与作业 AI 评分参考默认关闭；变量、预算、上传目录只读挂载和收尾见 [AI 部署说明](../README.md#ai-评分辅助) |
| `UPLOAD_DIR` | 宿主机上传文件目录，默认 `./data/uploads`，以只读方式挂载到后端 `/uploads`；下载或评分读取本地作业时须与 upload-bff 的存储一致。双读阶段保留历史挂载。[全量迁移](../rustfs/README.md#单机全量迁移)后通过 `compose.objects-only.yml` 解除挂载 |
| `OPENAPI_ENABLED` | OpenAPI 契约与 Swagger UI 开关，默认 `true`（仅 `super_admin` 可访问 `/v3/api-docs`、`/swagger-ui/**`）；生产不需要在线文档时设为 `false`（404） |
| `APP_SECURITY_TRUSTED_PROXIES` | 可信代理网段（默认回环+私网）；仅直连对端属于可信代理时才读取 `X-Forwarded-For`/`X-Real-IP`；后端可能被不可信内网直达时收窄 |
| `MARIADB_DATA_DIR`、`REDIS_DATA_DIR`、`UPLOAD_DIR` | 宿主机数据目录，默认 `./data/mariadb`、`./data/redis`、`./data/uploads`（上传目录只读挂载给后端） |
| `APP_REDIS_USER`、`APP_REDIS_USER_PASSWORD` | 可选 Redis ACL 预置；后端当前使用默认用户 + `REDIS_PASSWORD` 认证，不消费该 ACL 用户；保持 `APP_REDIS_USER_PASSWORD` 为空即可（详见 §7） |

### 3.2 启动

```bash
cd deploy/docker-single
docker compose --env-file .env up -d --build
docker compose ps
docker compose logs -f backend
```

启动顺序由 Compose 编排：`mariadb` 健康 + `redis` 健康 → `redis-init` 完成 → `backend` 启动。首次启动时 MariaDB 会在数据目录为空时执行 `../shared/mariadb/01-schema.sql` 创建 `gameeval` 库、表、种子菜单与事件；已有数据目录不会重复初始化。后端启动时 Flyway（`spring.flyway.enabled=${FLYWAY_ENABLED:true}`、`baseline-on-migrate=true`、`baseline-version=1`）检测到已有 schema 后记录基线 V1，并执行幂等增量 `V2__upgrade_from_legacy_deploy_schema.sql`；后续新增版本迁移（`V3+`）在启动时自动应用。`FLYWAY_ENABLED=false` 仅用于排障/特殊迁移，正常发布保持 `true`。

### 3.3 部署后验证

表数与迁移历史的预期值见[迁移手册 §5.1](../../docs/operations/database-migration.md)。

```bash
# 容器与健康状态
docker compose ps

# 数据库：表数量、Flyway 历史、事件与调度器
# 必须显式选择默认库（传入 "$MARIADB_DATABASE"，对应 .env 的 DB_NAME，默认 gameeval）；
#   未选库时查询 flyway_schema_history 会报 ERROR 1046 No database selected
# 确认事件 update_project_status 存在且 @@event_scheduler=1
docker compose exec mariadb sh -c 'mariadb -uroot -p"$MARIADB_ROOT_PASSWORD" "$MARIADB_DATABASE" -e "
  SELECT COUNT(*) AS tables_in_gameeval FROM information_schema.tables WHERE table_schema=DATABASE();
  SELECT installed_rank, version, description, type, success FROM flyway_schema_history ORDER BY installed_rank;
  SHOW EVENTS;
  SELECT @@event_scheduler;"'

# Redis：持久化配置与持久化状态
docker compose exec redis sh -c 'redis-cli -a "$REDIS_PASSWORD" CONFIG GET appendonly save dir'
docker compose exec redis sh -c 'redis-cli -a "$REDIS_PASSWORD" INFO persistence' | grep -E '^(loading|rdb_last_bgsave_status|aof_enabled|aof_last_write_status):'

# 后端日志（确认启动成功、无初始化/连接报错）
docker compose logs --tail=100 backend
```

接口冒烟：确认前端可访问 `${BACKEND_PORT}`（经反向代理时路径前缀为 `/api/v1`）；使用初始管理员登录 `POST /auth/login`，携带返回的 Access Token 访问 `GET /auth/me`、`GET /auth/routes`；`super_admin` 可访问 `GET /admin/monitor/health`。默认数据目录/备份目录不得提交到 Git。

## 4. 镜像拉取慢时

可提前分别拉取镜像（Dockerfile 构建阶段与运行阶段）：

```bash
docker pull maven:3.9.9-eclipse-temurin-17
docker pull eclipse-temurin:17-jre-alpine-3.22
docker pull mariadb:11.4
docker pull redis:7.2-alpine
```

## 5. 日常运维

### 5.1 只修改 Spring Boot 配置（`application-docker.yml`）

该文件以只读 bind mount 挂载到容器，**无需重新构建镜像**：

```bash
# 编辑 backend/application-docker.yml 后：
docker compose restart backend
```

### 5.2 修改 `.env`（环境变量）

`docker compose restart` **不会**应用新的环境变量；需要重建容器：

```bash
docker compose --env-file .env up -d backend
```

### 5.3 修改源码或 `pom.xml`

需要重新构建镜像并替换容器：

```bash
cd deploy/docker-single
docker compose --env-file .env up -d --build backend
```

> 升级前建议先给当前可用镜像打标签（如 `docker tag gameeval-backend:latest gameeval-backend:$(date +%Y%m%d%H%M%S)`），便于回退；见 §7。

### 5.4 启停与日志

```bash
docker compose stop backend          # 仅停后端（备份/恢复前）
docker compose start backend
docker compose down                  # 停止并移除容器（保留 ./data 与 .env；不删除数据）
docker compose logs -f --tail=200 backend
docker compose exec backend sh       # 进入后端容器（只读排查；不要在生产容器里改代码）
```

**禁止**在生产执行 `docker compose down -v`（会删除数据卷/绑定目录中的数据）；确需重置仅限隔离测试环境，且先备份。

### 5.5 数据库初始化与 Schema 变更

- 全新安装：数据目录为空时 MariaDB 自动导入 `../shared/mariadb/01-schema.sql`。后端启动时 Flyway 记录 V1 基线并执行 V2–V8，验证见 [§3.3](#33-部署后验证)。**已有数据目录不会因修改 `01-schema.sql` 而自动升级**。
- 升级既有库（B07 #31）：后端启动时 Flyway 自动执行 `src/main/resources/db/migration/` 中高于当前版本的迁移（旧部署 schema 由 `V2__upgrade_from_legacy_deploy_schema.sql` 幂等升级；后续变更新增 `V{N}__*.sql`）。迁移前必须先完整备份（见 §6）并确认数据库账号具备相应 DDL/`EVENT` 权限；`docker-single` 的 `MARIADB_USER` 由 MariaDB 镜像授予 `MARIADB_DATABASE.*` 全部权限，可执行迁移；如按最小权限拆分迁移/运行账号，请按 `docs/operations/database-migration.md` 配置。迁移失败/中断的恢复步骤见该文档与 `docs/operations/backup-restore.md`。**不要直接删除 `./data/mariadb` 再初始化**（会丢失全部业务数据）。
- 也可在隔离环境先创建空库再由应用启动让 Flyway 执行 V1–V8；`docker-single` 当前默认仍由 MariaDB initdb 导入权威 schema。
- `FLYWAY_ENABLED=false` 仅用于排障/特殊迁移（需自行确保 Schema 已迁移到位），正常发布不要关闭。
- 历史脚本 `src/main/resources/db/sql.sql`、`testSql.sql`、`sqlScheduler*.sql`、`db/devDataTransfer/*.sql` 已废弃/归档，不再用于本部署初始化。

## 6. 备份与恢复（摘要）

完整手册、保留策略、Redis 持久化与恢复、版本回退限制见 [../../docs/operations/backup-restore.md](../../docs/operations/backup-restore.md)。以下为单机常用命令（从 `deploy/docker-single/` 执行）：

```bash
# 逻辑备份（容器内读取环境变量，避免明文口令；gzip 压缩并校验）
set -euo pipefail
umask 077
BACKUP_DIR="${BACKUP_DIR:-/data/backup/mariadb}"; mkdir -p "$BACKUP_DIR"
FILE="$BACKUP_DIR/gameeval_$(date +%Y%m%d_%H%M%S).sql.gz"
docker compose exec -T mariadb sh -c 'mariadb-dump -uroot -p"$MARIADB_ROOT_PASSWORD" \
  --single-transaction --quick --routines --events --triggers --hex-blob \
  --default-character-set=utf8mb4 --add-drop-database --databases "$MARIADB_DATABASE"' | gzip > "$FILE"
gzip -t "$FILE" && sha256sum "$FILE" > "$FILE.sha256"
```

恢复前必须先停 `backend`、校验备份并确认目标环境（详见手册）。整库覆盖恢复（`--add-drop-database` 备份）后，需清理应用 Redis DB（`redis-cli -a "$REDIS_PASSWORD" -n 0 FLUSHDB`，**禁止 `FLUSHALL`**）再启动后端。Redis 数据持久化在 `${REDIS_DATA_DIR:-./data/redis}`（`dump.rdb` + `appendonlydir/`）；确需保留登录态时可一并快照数据目录（见手册 §5）。

## 7. 升级与回退

- **升级前**：完成数据库备份与校验；给当前后端镜像打旧版本 tag；记录 `.env`/`application-docker.yml` 变更；阅读 B07 迁移说明。
- **升级**：如 `pom.xml`/源码变化，用新代码构建镜像（可先 `docker tag gameeval-backend:latest gameeval-backend:rollback`）；执行 Schema 迁移（如需要）；`docker compose up -d --build backend`；做只读冒烟与日志检查。
- **回退**：停止后端 → 切回上一已验证镜像 tag（或 `docker compose up -d --no-build` 前先把镜像切回旧 tag）→ 若旧版本与当前 Schema 不兼容，恢复升级前数据库备份并清理 Redis → 启动并验证。**代码回退不会回滚数据库**；数据丢失窗口、备份校验、Redis 清理与 upload-bff 文件一致性见 `docs/operations/backup-restore.md` §6。

## 8. 安全基线

- `deploy/docker-single/.env` 权限 600，不入库、不随备份明文外传；文档/工单/聊天中不粘贴真实凭据。
- MariaDB 仅绑定 `127.0.0.1:13306`（本模板默认）；Redis 不映射宿主机；`BACKEND_PORT` 仅暴露给可信前端/反向代理，生产建议在其前放置 HTTPS 反向代理并限制管理入口。
- 替换全部默认占位值（`JWT_SECRET`、`DB_*`、`REDIS_PASSWORD`、`APP_ADMIN_INIT_*`、`FILE_RECEIPT_SECRET`）；`.env.example` 的 `admin123` 哈希仅用于演示。
- 生产建议完成首次初始化后设置 `APP_ADMIN_INIT_ENABLED=false` 并移除口令变量；日常管理使用个人账号。
- `APP_CORS_ALLOWED_ORIGINS` 仅允许实际前端来源；与 `AUTH_REFRESH_COOKIE_*` 的 HTTPS/SameSite 设置匹配。
- 代理信任边界（B05）：`APP_SECURITY_TRUSTED_PROXIES` 默认回环+私网（适配本模板的 nginx/反代）；仅 `remoteAddr` 属于可信代理才读取 `X-Forwarded-For`/`X-Real-IP`；若 backend 端口可能被不可信内网客户端直达，请收窄为仅反代地址。
- 安全基线（B05，详见 [docs/security/rbac-matrix.md](../../docs/security/rbac-matrix.md)）：`/admin/menus/**`、`/admin/monitor/**`、`/actuator/**` 仅 `ROLE_super_admin`；`GET /projects`、`POST/PUT /projects/**`、`/projects/*/end`、`/projects/*/statistics|export/**`、`/users/**`（`PUT /users/me/password` 除外）、`/groups/**`、`/reviewer-groups/**`、`/statistics/**` 及标准写接口仅 admin/super；`admin` 不可操作 `super_admin` 账号/会话；refresh 严格单次轮换（前端串行化）；SSE 仅 `/admin/monitor/stream` 接受 `?accessToken=`（访问日志脱敏）；`JWT_SECRET`/`FILE_RECEIPT_SECRET` 生产必须覆盖占位值。
- 已知问题/接受风险（未修复）：`endProject`/状态纠偏 `end_date` 冲突、登录/刷新无限流、CORS `*`、SSE 查询参数令牌、严格 refresh 并发重登、服务层直调残留、非 `normal` 提交等，完整清单见 rbac-matrix §10–§11。
- 定期备份并演练恢复；不要把备份文件放在 Web 可访问目录或提交到 Git。
- `APP_REDIS_USER*` 说明：`redis-init` 仅在 `APP_REDIS_USER_PASSWORD` 非空时执行 `ACL SETUSER`；后端配置使用 `REDIS_PASSWORD` 认证默认用户，**不消费该 ACL 用户**；且 ACL 用户为运行时创建、不随 RDB/AOF 持久化（Redis 重启后需重新初始化）。生产保持 `APP_REDIS_USER_PASSWORD` 为空即可。

## 9. 已知限制与验证记录

- B07（#31）：Flyway 11.8.2（`V1__baseline_schema.sql` + `V2__upgrade_from_legacy_deploy_schema.sql`）与权威 schema 已进入工作树；完整迁移/失败恢复/验证记录以 `docs/operations/database-migration.md` 与 `docs/adr/0002-schema-authority-and-migrations.md` 为准；本 README 的初始化/升级流程已按 Flyway 默认启用更新，B07 完成后由维护者复核。
- `.env.example` 未定义 `IP2REGION_XDB_PATH` 与 `APP_ADMIN_INIT_PASSWORD`：compose 中已用 `${VAR:-}` 兜底（默认空值，`docker compose config` 无未定义变量告警）；实际使用 `IP2REGION_XDB_PATHS` 与 `APP_ADMIN_INIT_PASSWORD_HASH`（或自行取消 `APP_ADMIN_INIT_PASSWORD` 注释），不影响运行。
- 2026-12-23 验证：以 `.env.example` 副本作为临时 env 执行
  `docker compose --env-file <tmp> -f deploy/docker-single/docker-compose.yml config` → 配置校验通过（0 warning，YAML 有效）；渲染结果中 MariaDB 端口 `host_ip: 127.0.0.1` + `published: "13306"`，backend 环境已注入 `FLYWAY_ENABLED`、`APP_CACHE_*`、`APP_CORS_ALLOWED_ORIGINS`、`APP_SECURITY_TRUSTED_PROXIES`（`127.0.0.0/8,::1/128,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16`）、`APP_TIME_ZONE`、`FILE_RECEIPT_SECRET/ISSUER/AUDIENCE`、`APP_STATISTICS_SUMMARY_BACKFILL_ENABLED`、`JWT_*`、`AUTH_REFRESH_COOKIE_*`、`DB_*`、`REDIS_*`、`APP_ADMIN_INIT_*`。**未启动生产容器**；备份/恢复演练在独立隔离容器与独立演练库完成（见演练记录）。
