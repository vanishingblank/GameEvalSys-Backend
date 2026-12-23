# CT-DB（LXC 原生 MariaDB）初始化与升级

本目录面向 `deploy/lxc-multi-ct/` 的 `CT-DB`：独立安装的 MariaDB（部署基线 11.4），后端运行在 `CT-APP`。
完整迁移/失败恢复说明见 [`docs/operations/database-migration.md`](../../../docs/operations/database-migration.md)，
决策见 [`docs/adr/0002-schema-authority-and-migrations.md`](../../../docs/adr/0002-schema-authority-and-migrations.md)。

## 1. 文件

- `01-schema.sql`：**全新安装权威 Schema**（与 [`deploy/shared/mariadb/01-schema.sql`](../../shared/mariadb/01-schema.sql) 字节一致；含库创建、20 张业务表、索引/外键、菜单种子与事件 `update_project_status`）。
- 同步校验：`../../shared/mariadb/check-schema-sync.sh`（同时校验 shared/LXC 副本与 Flyway V1 主体一致）。

> 不要把 `src/main/resources/db/sql.sql`、`testSql.sql`、`sqlScheduler*.sql`、`db/devDataTransfer/*.sql` 当作新环境初始化来源（已废弃/归档）。

## 2. CT-DB 准备（全新安装）

1. 安装 MariaDB 11.4；按 `deploy/lxc-multi-ct/README.md` 配置网络、防火墙（仅允许 `CT-APP` 访问 3306）、NTP 与备份目录。
2. 在 MariaDB 配置（如 `/etc/mysql/mariadb.conf.d/50-server.cnf`，按发行版）中持久化以下设置并重启：

   ```ini
   [mysqld]
   event_scheduler = ON
   character-set-server = utf8mb4
   collation-server = utf8mb4_unicode_ci
   ```

   校验：

   ```bash
   mariadb -uroot -p -e "SELECT @@version, @@event_scheduler, @@character_set_server, @@collation_server;"
   ```

3. 创建库与账号（口令用强随机值；不要用 root 运行后端）。模板默认 `GRANT ALL`，可自动执行 Flyway：

   ```sql
   CREATE DATABASE IF NOT EXISTS gameeval CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
   CREATE USER 'gameeval'@'10.10.10.%' IDENTIFIED BY '<strong-password>';
   GRANT ALL PRIVILEGES ON gameeval.* TO 'gameeval'@'10.10.10.%';
   FLUSH PRIVILEGES;
   ```

   权限说明：`GRANT ALL ON gameeval.*` 已实测包含 DDL 与 `EVENT`，且非 SUPER 用户可创建事件；Flyway 默认以后端应用账号启动时执行迁移，不需要 SUPER。
   如需最小权限（推荐高安全环境）：
   - 迁移账号：`GRANT ALL PRIVILEGES ON gameeval.*`（或 `CREATE, ALTER, DROP, INDEX, REFERENCES, CREATE VIEW, SHOW VIEW, TRIGGER, EVENT` + 历史表 DML）；
   - 运行账号：`GRANT SELECT, INSERT, UPDATE, DELETE ON gameeval.*`；
   - 升级时先用迁移账号执行 Flyway（见 §4），运行账号的后端以 `FLYWAY_ENABLED=false` 启动。
   - 详见迁移手册 §4.7。

4. 初始化数据库（二选一）：

   **路径 A（默认，手工导入权威 schema）**

   ```bash
   mariadb -uroot -p < /path/to/ct-mariadb/01-schema.sql
   ```

   该脚本创建 `gameeval` 库、20 张表、种子与事件。启动 `CT-APP` 后端时，Flyway 检测到非空 schema 后记录基线 V1，并执行幂等 `V2`（无操作）。

   **路径 B（空库交由 Flyway 建库）**

   仅执行第 3 步的 `CREATE DATABASE` 与授权（不导入 schema）；启动后端时 Flyway 依次执行 `V1`（建表/种子/事件）与 `V2`（无操作）。应用账号需具备 DDL + `EVENT` 权限。

   > 路径 A 与路径 B 的最终结构完全一致（已实测）。

5. 验证（在 CT-DB 上）：

   ```bash
   mariadb -uroot -p gameeval -e "
     SELECT COUNT(*) AS tables FROM information_schema.tables WHERE table_schema='gameeval';
     SELECT installed_rank, version, description, type, success FROM flyway_schema_history ORDER BY installed_rank;
     SELECT EVENT_NAME, STATUS FROM information_schema.EVENTS WHERE EVENT_SCHEMA='gameeval';
     SELECT @@event_scheduler;"
   ```

   预期：`tables=21`（20 张业务表 + `flyway_schema_history`）、`1 BASELINE` + `2 SQL`、事件存在、调度器 `ON`。

## 3. 升级已有 CT-DB

1. **备份并校验**（见 [`docs/operations/backup-restore.md`](../../../docs/operations/backup-restore.md)）；记录 `CT-APP` 当前镜像 tag。
2. 选择迁移方式：

   **方式 A（默认）：后端启动自动迁移**

   在 `CT-APP` 更新后端镜像并 `docker compose --env-file .env up -d --build backend`（或先停后端再启动）。
   后端以 `DB_USER` 启动，Flyway 在 `gameeval` 上检测到旧 schema（无历史表）→ baseline V1 → 执行幂等 `V2`，补齐 `project` 提交/恶意配置列、`scoring_record.is_malicious`/索引、`submission_record`/`submission_score` 表；已有事件保留。

   **方式 B：迁移账号先行**

   在可访问 `CT-DB` 的管理机或 `CT-APP` 上使用迁移账号执行 Flyway CLI（已实测 `flyway/flyway:11.8`）：

   ```bash
   docker run --rm --network host \
     -v /path/to/GameEvalSys-Backend/src/main/resources/db/migration:/flyway/sql:ro \
     flyway/flyway:11.8 \
     -url='jdbc:mariadb://<CT-DB-IP>:3306/gameeval?useUnicode=true&characterEncoding=utf8&allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Shanghai' \
     -user='<migration-user>' -password='<password>' \
     -locations=filesystem:/flyway/sql \
     -baselineOnMigrate=true -baselineVersion=1 \
     -baselineDescription='Baseline existing schema' \
     -cleanDisabled=true migrate
   ```

   然后以运行账号、`FLYWAY_ENABLED=false` 启动后端（运行账号仅 DML）；或仍用 `GRANT ALL` 应用账号、保持 `FLYWAY_ENABLED=true`（启动时只会校验 up to date）。

3. 检查 `CT-APP` 日志：`Successfully baselined schema with version: 1` + `Successfully applied 1 migration ... now at version v2`，或 `Schema ... is up to date`。
4. 验证：§2 第 5 步 SQL + 关键业务只读冒烟。
5. 回退：停止后端 → 恢复备份 → 回退旧镜像（见 [`backup-restore.md`](../../../docs/operations/backup-restore.md)）。不要手工删表/改 `flyway_schema_history`。

> 极老库（2026-04-21 软删除改造之前）不适用 V2；请从备份恢复/重建，或按 [`devDataTransfer/README.md`](../../../src/main/resources/db/devDataTransfer/README.md) 顺序先执行历史脚本。

## 4. 账号与事件要点

- 应用账号不使用 root；备份可用独立账号或本机 root（限制来源）。
- 事件 `update_project_status` 由 schema/V1/V2 创建；`SET GLOBAL event_scheduler` **不由 schema/迁移执行**（需要 SUPER 且重启失效），必须在 MariaDB 配置文件持久化 `event_scheduler=ON`。
- 应用内 `CacheMaintenanceScheduler` 会定时纠偏项目状态，作为双保险；事件检查/临时调整见 [`docs/operations/database-migration.md`](../../../docs/operations/database-migration.md) 与 `deploy/README.md`。
- 备份时使用 `mariadb-dump --routines --events` 以包含事件（MariaDB 11.4 无 `mysqldump`）；见备份/恢复手册。

## 5. 失败恢复

- 迁移失败时 Flyway 在 `flyway_schema_history` 写入 `success=0` 并阻断启动；V2 幂等，修复根因后可用 `flyway repair` 清理失败记录并重新 `migrate`（实测流程见迁移手册 §7.3）。
- 若已出现数据异常或无法确认残留影响：按备份/恢复手册恢复升级前备份并回退镜像；恢复后校验历史表无失败记录、事件存在、表结构/行数与备份一致。
- 任何情况下不要在生产/共享库执行 `DROP DATABASE`、`TRUNCATE` 或 `flyway clean`。

## 6. 修改与同步

- `ct-mariadb/01-schema.sql` 必须与 `deploy/shared/mariadb/01-schema.sql` 保持字节一致；新增变更同时更新 Flyway 迁移（`V3+`）、共享 schema 与本副本，并运行 `check-schema-sync.sh`。
- 已发布的迁移文件不可修改；结构变更须先备份、在隔离库演练，并按迁移手册 §3.3 流程验证。
