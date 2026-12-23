# Shared Deployment Assets

本目录存放 `docker-single` 与 `lxc-multi-ct` 共用的数据库与 Redis 初始化资产，是**部署初始化的共享来源**；修改时需同时核对使用方（单机 Compose、LXC、测试依赖）与相关文档。

> 相关文档：部署总览 [../README.md](../README.md)；单机 [../docker-single/README.md](../docker-single/README.md)；LXC [../lxc-multi-ct/README.md](../lxc-multi-ct/README.md)；备份/恢复 [../../docs/operations/backup-restore.md](../../docs/operations/backup-restore.md)；Schema/迁移 [../../docs/operations/database-migration.md](../../docs/operations/database-migration.md) 与 [ADR-0002](../../docs/adr/0002-schema-authority-and-migrations.md)（B07 #31）；数据库初始化/升级的 B07 说明见 `mariadb/README.md`（B07 交付）。

## 1. 资产清单

| 路径 | 内容 | 使用方 |
|---|---|---|
| `mariadb/01-schema.sql` | **全新安装权威 Schema**：创建 `gameeval` 库（`utf8mb4`/`utf8mb4_unicode_ci`）、20 张业务表（含 `submission_record`、`submission_score`、4 张统计汇总表）、索引/外键、菜单与角色菜单种子数据（2 组 `INSERT`）、事件 `update_project_status`；不执行 `SET GLOBAL event_scheduler` | `deploy/docker-single`（挂载到 MariaDB `/docker-entrypoint-initdb.d/`）；`deploy/test/init-test-db.sh`（改写库名后导入 `gameeval_test`）；`deploy/lxc-multi-ct/ct-mariadb/01-schema.sql` 为同步副本（字节一致，`check-schema-sync.sh` 校验） |
| `mariadb/check-schema-sync.sh` | 校验 shared 与 LXC 副本字节一致、`01-schema.sql` 主体与 Flyway `V1__baseline_schema.sql` 一致、V1 不含 `CREATE DATABASE/USE` | 修改 Schema 后运行：`./deploy/shared/mariadb/check-schema-sync.sh`（B07 交付） |
| `mariadb/README.md` | 权威 Schema 文件、全新安装/升级、事件与账号权限说明 | B07（#31）交付，详见 [mariadb/README.md](./mariadb/README.md) |
| `redis/redis.conf` | Redis 持久化与运行配置：`bind 0.0.0.0`、`protected-mode yes`、`appendonly yes`、`appendfsync everysec`、RDB `save 900 1 / 300 10 / 60 10000`、`dir /data` | `deploy/docker-single`（挂载到 `/usr/local/etc/redis/redis.conf`）；`deploy/lxc-multi-ct/ct-redis/redis.conf` 为同步副本（实测 `diff` 为空） |
| `redis/redis-init.sh` | Redis 一次性初始化：等待可达（最多 30 次×1s）→ 若 `APP_REDIS_USER_PASSWORD` 非空则 `ACL SETUSER` → 写入 `system:bootstrap:timestamp` | `deploy/docker-single` 的 `redis-init` 服务（一次性容器）；LXC 在 `CT-REDIS` 上手工执行 |

注意：

- `deploy/test/docker-compose.yml` 的测试 Redis **不使用** `redis/redis.conf`（默认不启用 AOF，数据可丢弃），与生产意向配置不同；不要据此判断生产持久化行为。
- 权威 schema 与 Flyway V1/V2 **只创建事件** `update_project_status`，不执行 `SET GLOBAL event_scheduler`（`SET GLOBAL` 需 SUPER 且重启失效）；事件调度器由服务配置开启：`deploy/docker-single` 通过 MariaDB 启动参数 `--event-scheduler=ON`，LXC 原生 MariaDB 必须在配置文件中设置 `event_scheduler=ON`。
- Schema 只包含结构、索引/外键、菜单/角色菜单种子与事件，不含业务用户/项目/评分数据；初始管理员由后端 `AdminInitializer` 在 `sys_user` 为空时创建。

## 2. 初始化流程（当前 + B07）

- **Docker 单机（`../docker-single`）**：MariaDB 首次启动且数据目录为空时自动执行挂载的 `mariadb/01-schema.sql`；Redis 启动后用 `redis/redis.conf` 加载配置，`redis-init` 根据 `APP_REDIS_USER_PASSWORD` 决定是否创建 ACL 用户，并写入 `system:bootstrap:timestamp`。
- **LXC（`../lxc-multi-ct`）**：`CT-DB` 上 `mariadb -uroot -p < ct-mariadb/01-schema.sql` 导入（与 shared 保持一致的副本）；`CT-REDIS` 使用 `ct-redis/redis.conf` 并执行 `ct-redis/redis-init.sh`；`CT-APP` 只运行后端容器。
- **B07 迁移机制（#31）**：`mariadb/01-schema.sql` 作为全新安装权威来源；Flyway 11.8.2 默认在后端启动时执行（`spring.flyway.enabled=${FLYWAY_ENABLED:true}`）：`src/main/resources/db/migration/V1__baseline_schema.sql`（与全新安装等价的基线，供空库直接执行）与 `V2__upgrade_from_legacy_deploy_schema.sql`（旧版 deploy schema 的幂等增量升级）；`baseline-on-migrate=true`、`baseline-version=1`、`validate-on-migrate=true`、`clean-disabled=true`。由 `01-schema.sql` 初始化的库在启动时记录基线 V1 后执行幂等 V2；空库则执行 V1+V2；两条路径与旧库升级后的结构一致（B07 已实测）。应用启动后库内共 **21** 张表（20 张业务表 + `flyway_schema_history`）。既有库升级、失败恢复、迁移版本记录、Flyway 与 compose 初始化职责边界、以及应用/迁移账号权限以 [../../docs/operations/database-migration.md](../../docs/operations/database-migration.md)、[mariadb/README.md](./mariadb/README.md) 和 [../lxc-multi-ct/ct-mariadb/README.md](../lxc-multi-ct/ct-mariadb/README.md) 为准。**禁止直接修改生产库结构或手工执行 DDL；`FLYWAY_ENABLED=false` 仅限排障/特殊迁移。**
- 历史脚本（`src/main/resources/db/sql.sql`、`testSql.sql`、`sqlScheduler*.sql`、`db/devDataTransfer/*.sql`）已标为历史/废弃（见 `src/main/resources/db/README.md` 与 `db/devDataTransfer/README.md`），不再作为新环境初始化依据。

## 3. Redis 持久化与初始化说明

- `redis/redis.conf`：AOF（`appendonly yes`、`appendfsync everysec`，最多约 1 秒数据窗口）+ RDB 快照；`dir /data` 在 Docker 中由 `${REDIS_DATA_DIR:-./data/redis}` 挂载，在 LXC 中需按实际数据目录调整（如 `/var/lib/redis`）。
- `redis/redis-init.sh` 幂等：可重复执行；`REDIS_HOST`/`REDIS_PORT`/`REDIS_PASSWORD` 指定连接；`APP_REDIS_USER`（默认 `gameeval`）+ `APP_REDIS_USER_PASSWORD` 仅在密码非空时创建 ACL 用户。
- **后端不消费 ACL 用户**：`application*.yml` 使用默认用户 + `REDIS_PASSWORD` 认证；`APP_REDIS_USER*` 仅为可选预置；且 `ACL SETUSER` 为运行时配置，不随 RDB/AOF 持久化，Redis 重启后需重新初始化或改用 `aclfile`。不建议在生产启用该可选 ACL 用户除非已按 ACL 方案完整配置后端连接。
- Redis 仅保存运行态数据（会话/刷新令牌/黑名单/tokenVersion/在线索引/缓存/路由缓存/重算任务状态）；丢失不影响 MariaDB 业务数据，但所有用户需重新登录、缓存重建。备份/恢复与数据库恢复后的 Redis 清理（`FLUSHDB`，禁止 `FLUSHALL`）见 [backup-restore.md](../../docs/operations/backup-restore.md) §5。

## 4. 修改共享资产的流程

Schema（`mariadb/01-schema.sql`）：

1. 通过 B07 的迁移机制修改：新增 `src/main/resources/db/migration/V{N}__*.sql`（已发布的 V1/V2 不可修改），并同步权威 `01-schema.sql`，使“全新安装”与“升级后结构”一致。
2. 同步 `deploy/lxc-multi-ct/ct-mariadb/01-schema.sql`，确保与 `shared/mariadb/01-schema.sql` 字节一致（`diff -q` 为空）。
3. 更新 `src/test/resources/db/test-fixtures.sql`（如测试依赖新结构）、`docs/operations/database-migration.md`、`docs/operations/backup-restore.md`（备份/恢复注意事项）、`docs/adr/0002-schema-authority-and-migrations.md`（如决策变化）与相关 README。
4. 在隔离环境验证：全新库导入、旧版 schema 副本升级（幂等/重复执行）、测试夹具可运行、`mariadb-check` 与事件存在；保留命令与结果。
5. 生产升级前备份；按 B07 流程执行迁移；不要在已有数据目录上直接重放 `01-schema.sql` 或 `DROP DATABASE`。

Redis（`redis/redis.conf` / `redis/redis-init.sh`）：

1. 同步 `deploy/lxc-multi-ct/ct-redis/redis.conf`（与 shared 保持一致），`diff -q` 校验。
2. 修改初始化脚本后做 `sh -n` 语法检查，并在隔离环境验证幂等与失败提示。
3. 更新 `docs/operations/backup-restore.md`（持久化/恢复步骤）与部署 README；涉及 Redis 连接/键的改动同步后端配置与缓存文档。
4. 生产变更前评估是否会影响已有数据目录加载（AOF/RDB 兼容性、目录权限）；必要时先备份数据目录。

## 5. 校验命令

```bash
cd GameEvalSys-Backend
# Schema 三方同步（shared == LXC 副本；01-schema 主体 == Flyway V1；V1 不含 CREATE DATABASE/USE）
./deploy/shared/mariadb/check-schema-sync.sh
# 结构计数（2026-12-23 实测：20 张业务表、1 个事件、2 组种子 INSERT、493 行）
grep -c '^CREATE TABLE' deploy/shared/mariadb/01-schema.sql
grep -c '^CREATE EVENT' deploy/shared/mariadb/01-schema.sql
grep -n '^CREATE EVENT\|^INSERT INTO' deploy/shared/mariadb/01-schema.sql
# Redis 配置同步与脚本语法
diff -q deploy/shared/redis/redis.conf deploy/lxc-multi-ct/ct-redis/redis.conf
sh -n deploy/shared/redis/redis-init.sh && echo 'redis-init.sh syntax OK'
```

> 应用启动（Flyway 执行后）在库内查询 `information_schema.tables` 应为 21（20 业务表 + `flyway_schema_history`），且 `flyway_schema_history` 含 `1 BASELINE` 与 `2 SQL`；仅导入 schema 未启动应用时为 20。

> 共享资产不包含任何真实凭据或业务数据；禁止在此目录提交 `.env`、备份文件或生产数据。
