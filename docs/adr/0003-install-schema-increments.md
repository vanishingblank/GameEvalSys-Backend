# ADR-0003 全新安装 Schema 的前向增量校验

## 状态

- Accepted，2026-12-24
- 决策者为后端维护者，关联 AI-B01
- 适用于 Docker 与 LXC 安装 SQL、Flyway 迁移和 MariaDB CI

## 背景

ADR-0002 用全新安装 SQL、字节一致的 LXC 副本和 Flyway 基线保证 B07 的安装与升级路径对齐。旧门禁把 `USE gameeval;` 后的所有内容与 V1 对比，所以追加合法的迁移也会失败。为两份安装脚本追加相同的 V3/V10 临时片段后，已复现上述误报。

## 决策

- 固定已发布 V1、V2 的 SHA-256 摘要。V1 在目标 schema 内执行，不能包含 `CREATE DATABASE` 或 `USE`。V2 由 Flyway 处理旧库升级。
- 全新安装 SQL 依次包含建库头部、V1 原文、V3+ 安装片段。每段由独占一行的 `-- BEGIN <迁移文件名>` 与 `-- END <迁移文件名>` 包围，中间保留 Flyway 文件原文（含末尾换行）。例如 V3 的开始标记为 `-- BEGIN V3__ai_generation.sql`。
- V3+ 使用 `V<N>__<描述>.sql`。每个整数版本唯一，版本号使用无前导零的十进制，允许空号，安装片段按数值升序连续追加。两份安装文件保持字节一致。
- 安装入口先执行 V3+ 片段，应用启动后 Flyway 依旧执行相同迁移并记入历史。因此安装片段须能在这两个执行环节重复运行。

## 备选方案与取舍

| 方案 | 影响 |
|---|---|
| 在安装 SQL 中用边界同步 Flyway 原文（采用） | 两种安装入口继续直接导入 SQL，门禁可验证完整内容和顺序 |
| 安装入口仅创建空库，由应用运行全部迁移 | 需要更改 Docker/LXC 的默认首装流程和启动条件 |

## 后果

后续增加迁移时，维护者同步追加两份安装 SQL 并运行门禁。LXC 可以继续直接导入单份安装脚本。安装文件关系和追加步骤见第 3 节。 [数据库迁移手册](../operations/database-migration.md)

## 验证与证据

- `./deploy/shared/mariadb/check-schema-sync.sh` 校验两份安装脚本、V1/V2 摘要和按数值顺序拼接的安装主体。
- `./deploy/shared/mariadb/test-check-schema-sync.sh` 在临时目录运行 19 个用例，覆盖 V1/V2 兼容、V3/V10 数值排序、缺失或篡改的 SQL、错误边界、无效名称和重复版本。旧门禁在合法追加用例中退出 1，新门禁全部通过。
- `SchemaMigrationPathsTest` 随 `clean verify` 在隔离 MariaDB 上运行，对比空库 Flyway、最新安装 SQL 后 Flyway、含合成数据的 V2 库升级三条路径，并检查重跑 Flyway 的结果。

## 回滚与演进

业务增量应用前，可以一起撤除拼接规则与校验。发布后须保留等价校验，已应用的迁移通过新增版本演进。数据库与应用回退按 [迁移失败与恢复方案](../operations/database-migration.md#7-迁移失败与恢复方案) 执行。

## 参考

- [ADR-0002 权威 Schema 与版本化迁移机制](./0002-schema-authority-and-migrations.md)
- [安装 Schema 门禁](../../deploy/shared/mariadb/check-schema-sync.sh)
