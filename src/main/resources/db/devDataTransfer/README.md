# devDataTransfer（历史手工迁移，只读归档）

> 状态：**只读归档，不再执行于新环境**。权威全新安装 Schema 见
> [`deploy/shared/mariadb/01-schema.sql`](../../../../../deploy/shared/mariadb/01-schema.sql)；
> 版本化迁移见 [`src/main/resources/db/migration/`](../migration/)；
> 完整说明见 [`docs/operations/database-migration.md`](../../../../../docs/operations/database-migration.md)。

本目录中的 9 个 SQL 是 2026-03 ~ 2026-06 开发期的人工增量脚本：非幂等、依赖当时的库结构、
部分脚本会写入/改写业务数据（如补默认分类、回填项目状态），且文件名/执行先后并不自解释。
保留它们用于历史追溯与极老库的应急升级参考，**不得**用于全新安装、测试库初始化或 CI。

## 1. 文件清单与去向

| 顺序 | 文件 | 变更内容 | 在权威 schema / 迁移中的状态 |
|---|---|---|---|
| 1 | `project_group基础数据数据迁移至project_group_nfo.sql` | 2026-03-12：把 `project_group` 拆为 `project_group_info`（小组主数据）+ `project_group`（项目-小组关系）；重建 `scoring_record` 外键 | 已并入旧部署 schema 与 V1；**不幂等**，失败重跑会丢临时表/报错 |
| 2 | `20260328_scoring_record_relation_to_group_info.sql` | `scoring_record.group_id` → `group_info_id`，重建唯一键与复合外键 | 已并入旧部署 schema 与 V1；**不幂等** |
| 3 | `20260417_scoring_standard_add_indicator_category.sql` | 新增 `scoring_indicator_category` 与 `scoring_indicator.category_id`；可选补“默认分类” | 表/列已并入 V1；补数据属可选历史操作，V1 不执行 |
| 4 | `20260419_project_datetime_status_baseline.sql` | `project.start_date/end_date` 由 DATE 改 DATETIME；按时间重算 status；创建事件 | 已并入旧部署 schema 与 V1/V2（事件由 V1/V2 创建） |
| 5 | `20260421_project_group_reviewer_isDelete.sql` | `project` / `project_group_info` / `reviewer_group` 加 `is_deleted` 与索引 | 已并入旧部署 schema 与 V1 |
| 6 | `20260421_sys_user_isDelete.sql` | `sys_user` 加 `is_deleted`/`deleted_time`/`delete_token`，唯一键改为 `uk_username_token` | 已并入旧部署 schema 与 V1；注意它创建的索引名为 `idx_sys_user_deleted_enabled`，权威 schema 使用 `idx_is_deleted_enabled`（语义相同、名称不同） |
| 7 | `20260423_project_add_malicious_rule_config.sql` | `project` 加 `malicious_rule_type` / `malicious_score_lower` / `malicious_score_upper` | 已并入 **V2** 与 V1/权威 schema |
| 8 | `20260423_scoring_record_add_is_malicious.sql` | `scoring_record` 加 `is_malicious` 与 `idx_project_user_malicious` | 已并入 **V2** 与 V1/权威 schema |
| 9 | `20260612_project_submission_config.sql` | `project` 加 `allow_submission`、`submission_*`、`enable_ai_scoring`、`enable_resubmit` | 已并入 **V2** 与 V1/权威 schema |

> 另：`submission_record` / `submission_score` 两张表只出现在较新的 `sql.sql`/当前代码与权威 schema 中，
> 没有对应的人工脚本；旧库升级由 **V2** 的 `CREATE TABLE IF NOT EXISTS` 补齐。

## 2. 何时还需要这些脚本

- **推荐**：从升级前备份恢复，或直接使用当前权威 schema 重建后导入数据。
- **仅当**库早于 2026-04-21 软删除改造（`testSql.sql` 时代：缺 `is_deleted`、`start_date` 为 DATE、
  缺 `scoring_indicator_category` 等）且无法重建时，才按上表 1→9 顺序人工执行（先备份、在隔离库演练）。
  执行完后由 Flyway 接管：首次启动会 baseline 到 V1 并执行幂等的 V2（此时 V2 基本为无操作）。
- **Flyway V2 的适用范围**：至少已是旧版部署 schema（2026-06 前后 HEAD）或已执行上述历史脚本的库；
  V2 **不覆盖** 2026-04-21 之前的极老结构。

## 3. 约束

- 不要修改本目录 SQL 文件内容（保持历史原貌）；需要新变更请新增 `src/main/resources/db/migration/V{N}__*.sql`。
- 不要把这里的脚本加入 Docker entrypoint、CI 或 `deploy/test/init-test-db.sh`。
- 任何升级前先备份（见 [`docs/operations/backup-restore.md`](../../../../../docs/operations/backup-restore.md)）。
