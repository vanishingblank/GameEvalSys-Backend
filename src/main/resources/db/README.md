# 数据库脚本与迁移

权威来源与执行入口：

- **全新安装权威 Schema**：[`deploy/shared/mariadb/01-schema.sql`](../../../../deploy/shared/mariadb/01-schema.sql)
  （LXC 同步副本：[`deploy/lxc-multi-ct/ct-mariadb/01-schema.sql`](../../../../deploy/lxc-multi-ct/ct-mariadb/01-schema.sql)）。
- **版本化迁移（Flyway）**：[`migration/`](./migration/)
  - `V1__baseline_schema.sql`：完整基线（与 01-schema 主体一致，不含 CREATE DATABASE/USE）。
  - `V2__upgrade_from_legacy_deploy_schema.sql` 补齐旧部署结构，随后继续执行待迁移的版本。
  - V3 起的迁移还须按版本顺序追加到两份安装 SQL。各版本的用途见[迁移清单](../../../../docs/operations/database-migration.md#45-迁移文件说明)。
- **决策与操作文档**：
  - [`docs/adr/0002-schema-authority-and-migrations.md`](../../../../docs/adr/0002-schema-authority-and-migrations.md)
  - [ADR-0003 安装脚本增量校验](../../../../docs/adr/0003-install-schema-increments.md)
  - [`docs/operations/database-migration.md`](../../../../docs/operations/database-migration.md)
- **部署/初始化说明**：[`deploy/shared/mariadb/README.md`](../../../../deploy/shared/mariadb/README.md)。

## 本目录文件状态

| 文件/目录 | 状态 | 说明 |
|---|---|---|
| `migration/` | **生效** | Flyway 迁移目录（`classpath:db/migration`）；新增结构变更放这里 |
| `sql.sql` | 已废弃（仅历史参考） | 旧版全量建表；缺事件，不再同步，不得用于初始化/测试/基线 |
| `testSql.sql` | 已废弃（仅历史参考） | 早期测试脚本 + 2026-03-12 拆分迁移，内部已不自洽 |
| `sqlScheduler.sql` | 已废弃（历史手工脚本） | 事件创建脚本；事件已由权威 schema 与 V1/V2 创建，文件内含重复事件定义 |
| `sqlSchedulerManage.sql` | 已废弃（历史运维查询） | 事件检查/临时调整语句，仅排障参考 |
| `devDataTransfer/` | 只读归档 | 9 个历史手工增量脚本；见 [`devDataTransfer/README.md`](./devDataTransfer/README.md) |

## 新增结构变更流程（简述）

1. 新建 `migration/V{N}__<描述>.sql`（N 递增；已发布迁移不可修改）。
2. 按 ADR-0003 将迁移原文同步追加到 `deploy/shared/mariadb/01-schema.sql` 与 LXC 副本，在仓库根目录执行 `./deploy/shared/mariadb/check-schema-sync.sh`。
3. 在旧版 Schema 副本上升级验证 + 空库/01-schema 初始化的新库对比，确认结构一致、数据/约束完整、重复执行无副作用。
4. 同步文档与测试夹具。详细步骤见 [`docs/operations/database-migration.md`](../../../../docs/operations/database-migration.md)。
