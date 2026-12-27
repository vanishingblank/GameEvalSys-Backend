# deploy/shared/mariadb（权威数据库 Schema 与初始化资产）

本目录是 Docker 与 LXC 共用的 MariaDB 初始化资产。完整迁移/升级/失败恢复说明见
[`docs/operations/database-migration.md`](../../../docs/operations/database-migration.md)，
决策记录见 [ADR-0002](../../../docs/adr/0002-schema-authority-and-migrations.md) 和 [ADR-0003](../../../docs/adr/0003-install-schema-increments.md)。

## 1. 文件

| 文件 | 作用 |
|---|---|
| `01-schema.sql` | **全新安装权威 Schema**：`CREATE DATABASE/USE gameeval`、28 张业务表（含 V8 `ai_settings`）、索引/外键、菜单/角色菜单种子及 `update_project_status` 事件 |
| `check-schema-sync.sh` | 校验两份安装文件一致、V1/V2 摘要及安装文件中的 V1 原文与 V3+ 安装片段 |

同步关系：

```text
deploy/shared/mariadb/01-schema.sql
  = 数据库创建/USE 头部 + src/main/resources/db/migration/V1__baseline_schema.sql 原文
    + 嵌入 BEGIN/END 标记的 V3+ 片段（按版本数值升序）
deploy/lxc-multi-ct/ct-mariadb/01-schema.sql
  = deploy/shared/mariadb/01-schema.sql 的字节一致副本
```

修改结构后请运行：

```bash
cd GameEvalSys-Backend
./deploy/shared/mariadb/check-schema-sync.sh
```

## 2. 全新安装

- **Docker 单机**：`deploy/docker-single/docker-compose.yml` 将本目录 `01-schema.sql` 挂载到
  `/docker-entrypoint-initdb.d/`；数据目录为空时首次启动自动导入，后端启动时 Flyway 记录 V1 基线并执行 V2 及后续幂等迁移。
- **LXC**：见 [`deploy/lxc-multi-ct/ct-mariadb/README.md`](../../lxc-multi-ct/ct-mariadb/README.md)；
  可手工导入 `01-schema.sql`，或只创建空库并授权后由后端 Flyway 执行完整迁移链（两条路径的最终结构由迁移集成测试比较）。
- **测试/CI**：`deploy/test/init-test-db.sh` 会改写 `CREATE DATABASE IF NOT EXISTS gameeval` 与
  `^USE gameeval;` 后导入本文件；`scripts/run-backend-tests.sh` 与 CI 均使用该路径。

两条路径的 Flyway 行为：

| 路径 | 初始化 | 后端首次启动 | 最终结构 |
|---|---|---|---|
| A（默认） | 导入 `01-schema.sql`（非空库、无历史表） | 记录 V1 基线，幂等执行 V2–V10 | 当前权威结构 |
| B | 仅创建空库 `gameeval`（`utf8mb4`/`utf8mb4_unicode_ci`）并授权 | 依次执行 V1–V10 | 与 A 完全一致 |

## 3. 已有库升级

升级由后端启动时的 Flyway 自动完成（Docker/LXC 默认 `FLYWAY_ENABLED=true`），或按
[`docs/operations/database-migration.md`](../../../docs/operations/database-migration.md) §4.6 使用 Flyway CLI
（`flyway/flyway:11.8`，已验证）先迁移。流程：

1. **先备份并校验**（见 [`docs/operations/backup-restore.md`](../../../docs/operations/backup-restore.md)）。
2. 停止后端，更新镜像并启动。确认日志显示所有待迁移版本已成功应用，或已有结构处于最新版本。
3. 只读校验表数量（28 张业务表及历史表）、V10 成功记录、事件和 `@@event_scheduler`。

- 旧版 deploy schema（18 表）先由 V2 补齐基线结构，随后应用 V3–V10。V3 新增 AI 运行审计与预算三张表，V4 追加可空的 `scoring_indicator.rubric_levels` JSON 列，V5 新增统计报告表与运行租约字段，V6 新增互评名单与成员两表，V7 新增作业 AI 评分任务表、AI 参考分字段与提交/评分菜单，V8 新增 AI 运行配置表 `ai_settings` 与超管「AI 配置」菜单。V9 增加分业务 AI 限额，V10 增加答辩材料提交方式并允许答辩附件为空。
- 极老库（2026-04-21 软删除改造之前）不适用 V2，请从备份恢复/重建，或按
  [`src/main/resources/db/devDataTransfer/README.md`](../../../src/main/resources/db/devDataTransfer/README.md) 顺序先做历史升级。
- 失败恢复（`flyway repair` + 重跑、或恢复备份）见迁移手册 §7。

## 4. 事件与调度器

- 事件 `update_project_status` 由 `01-schema.sql` / Flyway `V1` / `V2` 创建（`CREATE EVENT IF NOT EXISTS`；已有事件不覆盖）。
- **本目录/迁移不执行 `SET GLOBAL event_scheduler`**（该变量需要 SUPER，且重启即失效，也会导致非 SUPER 应用账号执行 Flyway 失败）：
  - Docker：`deploy/docker-single/docker-compose.yml` 已传 `--event-scheduler=ON`。
  - LXC：在 MariaDB 配置中设置 `event_scheduler = ON` 并重启，见 `ct-mariadb/README.md`。
  - 应用内 `CacheMaintenanceScheduler` 会定时纠偏项目状态，作为双保险。
- 检查（在数据库中执行）：

```sql
SELECT @@event_scheduler;
SHOW EVENTS;
SHOW CREATE EVENT update_project_status;
```

## 5. 账号权限

- Docker/LXC 模板默认给应用账号 `GRANT ALL PRIVILEGES ON gameeval.*`：已实测包含 DDL 与 `EVENT`，且非 SUPER 可创建事件，可自动执行 Flyway。
- 如需最小权限拆分（迁移账号 DDL/EVENT + 运行账号仅 DML），按迁移手册 §4.7 执行，并在升级时以迁移账号先迁移、运行账号以 `FLYWAY_ENABLED=false` 启动。
- 不要把 root 作为应用运行账号；`SET GLOBAL` 不纳入迁移。

## 6. 修改规则

- **不要修改已发布的迁移文件**（`V1`/`V2`/后续）；Flyway 会校验 checksum，改动会导致启动失败。新增结构变更请加 `V{N}__<描述>.sql`。
- 每次结构变更须同步：`src/main/resources/db/migration/V{N}__*.sql`、本目录 `01-schema.sql` 与 LXC 副本中的 V3+ 原文片段、测试夹具与文档。同步后运行 `check-schema-sync.sh`。
- 历史脚本 `src/main/resources/db/sql.sql`、`testSql.sql`、`sqlScheduler*.sql`、`db/devDataTransfer/*.sql` 已废弃/归档，不得作为初始化或迁移依据。
- 表定义沿用 `ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`（不显式写不同的 `COLLATE`），避免与旧表混用排序规则；字符集/排序规则细节见迁移手册 §3.2。
