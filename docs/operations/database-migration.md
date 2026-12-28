# 数据库初始化与版本化迁移

[单机 Docker](#5-docker-初始化与升级流程) · [LXC 多 CT](#6-lxc-初始化与升级流程) · [失败恢复](#7-迁移失败与恢复方案) · [备份手册](backup-restore.md) · [版本清单](#45-迁移文件说明)

本文适用于 MariaDB 11.4。后端使用 [Spring Boot 3.2.12 与 Flyway 11.8.2](../../pom.xml)，[迁移目录](../../src/main/resources/db/migration) 当前包含 V1–V10 和 V12。§2 与 §8 保留 V1/V2 引入时的对比和演练记录，当前验收以 §5.1 的检查结果为准。

## 1. 结论摘要

全新安装可以使用空库或完整安装 SQL。升级已有数据库时先备份并验证可恢复性，再让 Flyway 执行待应用的迁移。不要将安装 SQL 重放到已有数据库。

> **文件迁移单独执行。** Flyway 只处理数据库。切换 RustFS 或其他私有 S3 桶时，按[对象存储手册](../../deploy/rustfs/README.md)核验附件、回执和历史路径。备份范围须包括上传目录或桶中对应的原件。

| 问题 | 结论 |
|---|---|
| 全新安装权威 Schema | `deploy/shared/mariadb/01-schema.sql`；`deploy/lxc-multi-ct/ct-mariadb/01-schema.sql` 为**字节一致**的同步副本（`sha256` 相同） |
| 版本化迁移 | 使用同版本的 `flyway-core` 和 `flyway-mysql`。已发布的迁移保持原文，结构变更追加新版本 |
| 已有库基线 | `baseline-on-migrate=true`、`baseline-version=1`：已有非空库首次接入时记为 V1 基线，随后执行 V2 及后续迁移 |
| 迁移文件 | V1 基线、V2 旧部署补齐、V3 AI 审计与预算、V4 评分分档、V5 统计报告、V6 互评名单、V7 作业 AI 评分、V8 AI 运行配置、V9 分业务限额、V10 答辩材料提交模式、V12 班级与课堂项目 |
| 全新库两条路径 | 路径 A 先导入 `01-schema.sql`，然后由 Flyway 标记 V1 并执行 V2 及后续迁移。路径 B 由 Flyway 在空库执行 V1 起的完整迁移链。 |
| 历史脚本 | `src/main/resources/db/sql.sql`、`testSql.sql`、`sqlScheduler*.sql`、`db/devDataTransfer/*.sql` 已废弃/归档，不再作为初始化或迁移依据（保留，未删除） |
| 事件调度器 | 权威 schema 与 V1/V2 只创建事件 `update_project_status`（`CREATE EVENT IF NOT EXISTS`）；**不执行 `SET GLOBAL event_scheduler`**，调度器由服务配置开启（Docker `--event-scheduler=ON`，LXC `event_scheduler=ON`） |
| 失败恢复 | 先备份。修正根因后用 `flyway repair` 清理失败记录，再重跑幂等迁移。严重异常按 [备份/恢复手册](./backup-restore.md) 恢复备份并回退应用镜像 |

## 2. B07 基线与 Schema 漂移清单（V1/V2 实测）

### 2.1 文件盘点

| 文件 | 状态 | 说明 |
|---|---|---|
| `deploy/shared/mariadb/01-schema.sql` | **权威（全新安装）** | B07 基线含 20 张表、菜单/角色菜单种子及事件，当前安装文件还含 V3+ 片段 |
| `deploy/lxc-multi-ct/ct-mariadb/01-schema.sql` | 同步副本 | 与 shared 内容完全一致（`sha256` 校验） |
| `src/main/resources/db/migration/V1__baseline_schema.sql` | **生效（Flyway 基线）** | 对应 `01-schema.sql` 建库头部之后的 V1 原文，库级语句由安装文件提供 |
| `src/main/resources/db/migration/V2__upgrade_from_legacy_deploy_schema.sql` | **生效（Flyway 增量）** | 旧 deploy schema 幂等补齐到 B07 基线结构 |
| `src/main/resources/db/sql.sql` | 已废弃（历史参考） | 较新的旧全量脚本（20 表 + 种子），**缺事件**，不再同步 |
| `src/main/resources/db/testSql.sql` | 已废弃（历史参考） | 早期测试脚本 + 2026-03-12 拆分 `project_group` 迁移；基础表结构与尾部迁移已不自洽，不可直接执行 |
| `src/main/resources/db/sqlScheduler.sql` | 已废弃（历史手工脚本） | 事件创建脚本；含重复事件定义，事件现由权威 schema/V1/V2 创建 |
| `src/main/resources/db/sqlSchedulerManage.sql` | 已废弃（历史运维查询） | 事件检查/临时调整语句 |
| `src/main/resources/db/devDataTransfer/*.sql` | 只读归档 | 9 个历史手工增量脚本，映射与顺序见 [devDataTransfer/README.md](../../src/main/resources/db/devDataTransfer/README.md) |

### 2.2 旧版部署 Schema 到 B07 基线结构

此处比较旧部署库的 18 张表和 V1 基线的 20 张表。V3 及以后版本见[迁移文件说明](#45-迁移文件说明)。

| 对象 | 旧版 deploy schema | B07 基线 / V1 | 迁移归属 |
|---|---|---|---|
| `project` 列 | 缺 13 列 | 有 `allow_submission`、`submission_start_date`、`submission_end_date`、`submission_file_types`、`submission_ppt_types`、`submission_max_size`、`submission_ppt_max_size`、`submission_required`、`enable_ai_scoring`、`enable_resubmit`、`malicious_rule_type`、`malicious_score_lower`、`malicious_score_upper` | **V2**（按 V1 列顺序 `AFTER` 补齐） |
| `scoring_record` | 缺 `is_malicious` 列与 `idx_project_user_malicious` 索引 | 均有 | **V2** |
| `submission_record` | 表不存在 | 建表（提交记录、`uk_submission_project_user`、3 个外键） | **V2**（`CREATE TABLE IF NOT EXISTS`） |
| `submission_score` | 表不存在 | 建表（作业评分记录，预留 AI/教师双轨评分） | **V2**（`CREATE TABLE IF NOT EXISTS`） |
| 事件 `update_project_status` | 已有（`BEGIN...END`） | 有（同定义，`CREATE EVENT IF NOT EXISTS`） | 旧库保留已有事件；缺失时由 **V2** 创建 |
| 其余 16 张表、列、索引、外键、种子数据 | 与 V1 一致 | 与旧部署一致 | 无差异（V2 不改动） |

其他说明：

- `sql.sql` 有 20 张表与种子，但**不含事件**；从 `sql.sql` 初始化的库在 Flyway 首次启动时记录 V1 基线，V2 仅补建事件，然后执行当前待迁移的后续版本。
- `testSql.sql` 更老：`sys_user`/`project`/`project_group_info`/`reviewer_group` 缺软删除字段、`project.start_date/end_date` 为 `DATE`、缺 `scoring_indicator_category` 与 `category_id`、缺恶意打分/提交配置/提交表等；**不属于 V2 适用范围**（见 §4.4）。
- 历史脚本 `20260421_sys_user_isDelete.sql` 创建的索引名是 `idx_sys_user_deleted_enabled`，权威 schema 使用 `idx_is_deleted_enabled`（语义相同、名称不同）。从旧 deploy schema（已含正确索引名）升级或全新安装均一致；仅极老库按历史脚本升级后会保留旧索引名，不影响功能。
- 前端/后端代码对表列的使用核对：19 个实体类的全部字段在权威 schema 中均有对应列；`is_malicious`、`submission_record`、`submission_score`、`project.submission_*` 等关键对象已核对存在（见 §8.3）。

## 3. 权威 Schema 与文件同步规则

### 3.1 文件关系

```text
deploy/shared/mariadb/01-schema.sql
  = 数据库创建/USE 头部 + src/main/resources/db/migration/V1__baseline_schema.sql 原文
    + 按版本数值升序排列的 V3+ 片段
deploy/lxc-multi-ct/ct-mariadb/01-schema.sql
  = deploy/shared/mariadb/01-schema.sql 的字节一致副本
```

- `01-schema.sql` 必须保留 `CREATE DATABASE IF NOT EXISTS gameeval ...;` 与 `USE gameeval;`（Docker entrypoint、`deploy/test/init-test-db.sh` 的 sed 改写与 LXC 手工导入依赖这两行格式）。
- `V1__baseline_schema.sql` **不得**包含 `CREATE DATABASE`/`USE`（Flyway 在目标 schema 内执行）。V1/V2 摘要固定。V2 由 Flyway 执行，安装 SQL 从 V3 开始追加。
- 门禁依次核对 LXC 副本、V1/V2 摘要和安装 SQL 主体字节。自测使用临时文件验证正常追加与拒绝场景。

```bash
cd GameEvalSys-Backend
sha256sum deploy/shared/mariadb/01-schema.sql deploy/lxc-multi-ct/ct-mariadb/01-schema.sql
./deploy/shared/mariadb/check-schema-sync.sh
./deploy/shared/mariadb/test-check-schema-sync.sh
```

### 3.2 表、字符集与事件

- Flyway 另建 `flyway_schema_history` 记录安装及升级。V1 的 20 张业务表包括：`sys_user`、`sys_menu`、`sys_role_menu`、`scoring_standard`、`scoring_indicator_category`、`scoring_indicator`、`project`、`project_group_info`、`project_group`、`project_scorer`、`scoring_record`、`scoring_record_detail`、`submission_record`、`submission_score`、`project_statistics_project_summary`、`project_statistics_group_summary`、`project_statistics_indicator_summary`、`project_statistics_scorer_distribution_summary`、`reviewer_group`、`reviewer_group_member`。V3 增加 `ai_generation_run`、`ai_budget_bucket`、`ai_generation_call`，V5 增加 `ai_statistics_report`，V6 增加 `project_peer_roster`、`project_peer_member`，V7 增加 `ai_submission_grade`，V8 增加 `ai_settings`（AI 运行配置单行表），V12 增加班级和课堂项目相关的五张表。
- 种子：V1 基线为 20 条 `sys_menu`、35 条 `sys_role_menu`（与旧 schema/`sql.sql` 一致；已有库 baseline 时不会重复插入）；V7 追加「提交作业」「作业评分」2 条菜单和 4 条角色菜单；V8 追加「AI 配置」1 条超管菜单和 1 条 `super_admin` 角色菜单，V12 追加普通账号进入项目评分的隐藏路由及角色绑定，并为管理员开放评分工作台。
- 事件：`update_project_status`（每天 00:01 按 `start_date`/`end_date` 重算 `project.status`）。`01-schema.sql`、V1 使用 `DELIMITER $$ ... BEGIN ... END$$ ... DELIMITER ;`，V2 使用 `CREATE EVENT IF NOT EXISTS`（已有事件不覆盖）。
- **调度器开关**：schema/V1/V2 不再执行 `SET GLOBAL event_scheduler=ON`。Docker Compose 已通过 `--event-scheduler=ON` 开启；LXC 原生 MariaDB 需在配置文件中设置 `event_scheduler=ON` 并重启（见 §6）。应用内 `CacheMaintenanceScheduler` 会定时纠偏项目状态，作为双保险。
- 字符集/排序规则：库创建为 `utf8mb4 / utf8mb4_unicode_ci`；所有表沿用 `ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`（不显式指定 `COLLATE`，与旧表一致；MariaDB 11.4 下实际表排序规则为 `utf8mb4_uca1400_ai_ci`）。**新增表/迁移不要在同一库内引入显式不同的 `COLLATE`**，否则与旧表关联比较时可能出现 `Illegal mix of collations`。
- `01-schema.sql` 中数据库级 `CREATE DATABASE ... COLLATE utf8mb4_unicode_ci` 仅影响库默认；表仍按字符集默认排序规则创建。这是现有部署的既有行为，迁移保持不改。

### 3.3 新增结构变更（V3+）流程

1. 备份（升级前必须；见 §7）。
2. 新建 `src/main/resources/db/migration/V<N>__<描述>.sql`。使用递增的十进制整数版本号，可跳号，每个版本唯一且没有前导零。描述以英文字母或数字开头，后续可含下划线和连字符。已发布的迁移保持原文。
3. 在 `deploy/shared/mariadb/01-schema.sql` 尾部写入独占一行的 `-- BEGIN <迁移文件名>`，紧接迁移文件的原文和末尾换行，再写入 `-- END <迁移文件名>`。片段按数值版本顺序紧邻排列，迁移原文须保留末尾换行并避开保留边界标记。示例使用 `-- BEGIN V3__ai_generation.sql` 和 `-- END V3__ai_generation.sql`。更新 LXC 的字节一致副本，并运行 `check-schema-sync.sh`。
4. 在隔离环境执行 `./scripts/run-backend-tests.sh clean verify`，由 `SchemaMigrationPathsTest` 验证空库 Flyway、最新安装 SQL 后 Flyway、含合成数据的 V2 库升级。对比结构、菜单种子和保留的旧数据，并验证再次迁移无变化。
5. 同步测试夹具（`src/test/resources/db/test-fixtures.sql`）、文档与必要的备份说明；在 PR 中说明变更与回滚方式。
6. 迁移只做**可重复、向前兼容**的变更；删除列/表、改类型等破坏性变更须单独评审并走“扩展-回填-收缩”多版本流程。

以下示例仅适用于开发工作树。将 `name` 替换为已评审、可重复执行且尚未追加的迁移文件名，仅执行一次。安装 SQL 会先执行该片段，Flyway 随后再次执行并写入历史。

```bash
name=V11__example.sql  # 示例，替换为本次新增的迁移文件名
file="src/main/resources/db/migration/$name"
shared=deploy/shared/mariadb/01-schema.sql
test -s "$file" && ! grep -Fqx -- "-- BEGIN $name" "$shared" || exit 1
{
  printf '%s\n' "-- BEGIN $name"
  cat "$file"
  printf '%s\n' "-- END $name"
} >> "$shared"
cp "$shared" deploy/lxc-multi-ct/ct-mariadb/01-schema.sql
./deploy/shared/mariadb/check-schema-sync.sh
./deploy/shared/mariadb/test-check-schema-sync.sh
```

## 4. 版本化迁移机制（Flyway）

### 4.1 版本选择与风险评估

以下为引入 Flyway 时的选型记录，验证环境使用当时的 Spring Boot 3.2.5。当前依赖版本见 [pom.xml](../../pom.xml)。

| 方案 | 结论 |
|---|---|
| Flyway 9.22.3（Spring Boot 3.2.5 默认管理） | **不采用**。实测可运行，但官方仅支持到 MariaDB 10.11，MariaDB 11.4 启动时告警 “MariaDB 11.4 is newer than this version of Flyway and support has not been tested” |
| **Flyway 11.8.2（采用）** | 官方自 11.8.1 起支持 MariaDB 11.7；实测与 Spring Boot 3.2.5 自动配置兼容、对 MariaDB 11.4 无告警。`pom.xml` 用 `<flyway.version>11.8.2</flyway.version>` 覆盖 Boot 管理版本，并同时引入 `flyway-core` 与 `flyway-mysql`（版本保持一致） |
| 自研 SQL 迁移执行器 + 版本表 | 无新增运行时依赖，但需自行实现锁、校验、失败恢复、版本校验；能力不如 Flyway，故不采用（仅作为备选保留） |

**成本/风险**：

- 新增两个运行时依赖（`flyway-core`、`flyway-mysql`）及版本覆盖；已验证与 Spring Boot 3.2.5 / MariaDB 11.4 兼容。
- 应用启动时会自动执行迁移：若数据库账号权限不足或迁移 SQL 出错，会**阻断后端启动**（这是有意的 fail-fast，避免代码与 schema 不一致）。Docker/LXC 现有 `GRANT ALL ON gameeval.*` 已含 DDL 与 `EVENT`，满足要求。
- 未来升级 Spring Boot 时需复核 Flyway 版本兼容性；`flyway-core` 与 `flyway-mysql` 必须同版本。
- 迁移会写 DDL（MariaDB DDL 非事务性）：升级前必须备份、在维护窗口执行，并避免多实例同时首次升级；Flyway 通过历史表锁串行化迁移实例，但 DDL 仍需谨慎。

### 4.2 配置

`pom.xml`（B07 追加，未改动 JaCoCo 配置）：

```xml
<properties>
    <flyway.version>11.8.2</flyway.version>
</properties>
...
<dependency>
    <groupId>org.flywaydb</groupId>
    <artifactId>flyway-core</artifactId>
</dependency>
<dependency>
    <groupId>org.flywaydb</groupId>
    <artifactId>flyway-mysql</artifactId>
</dependency>
```

`src/main/resources/application.yml`（B07 追加的最小块；datasource/redis 仍由环境变量覆盖）：

```yaml
spring:
  flyway:
    enabled: ${FLYWAY_ENABLED:true}
    locations: classpath:db/migration
    baseline-on-migrate: true
    baseline-version: 1
    baseline-description: Baseline existing schema
    validate-on-migrate: true
    clean-disabled: true
```

- `FLYWAY_ENABLED=false` 仅用于排障/特殊迁移（例如拆分迁移账号、已用外部工具完成迁移）；正常发布保持 `true`。
- `clean-disabled: true` 禁止 `flyway clean` 清库；生产严禁开启。
- Docker/LXC 的 compose 已透传 `FLYWAY_ENABLED`；`application-test.yml` 不需要单独配置（继承 `application.yml` 的 `spring.flyway`；测试库为已有 `gameeval_test` 时标记 V1 基线并执行 V2 及后续待迁移版本）。
- 迁移文件位于 `src/main/resources/db/migration/`，打进 jar 的 `classpath:db/migration`。

### 4.3 各库状态下的行为矩阵

| 数据库状态 | Flyway 行为 | `flyway_schema_history` 结果 |
|---|---|---|
| 空库（无表） | 执行 V1（建表、种子与事件）、V2 及已发布的后续迁移 | `1 SQL`、`2 SQL` 及后续版本 |
| 由 `01-schema.sql` 初始化的非空库（无历史表） | 记为 V1 基线，再执行 V2 及已安装的幂等 V3+ 迁移 | `1 BASELINE`、`2 SQL` 及后续版本 |
| 旧版 deploy schema 库（无历史表，含旧数据） | 记为 V1 基线，经 V2 补齐旧结构，再执行已发布的后续迁移 | `1 BASELINE`、`2 SQL` 及后续版本 |
| `sql.sql` 初始化的库（无历史表、无事件） | 记为 V1 基线，由 V2 补建事件，再执行已发布的后续迁移 | `1 BASELINE`、`2 SQL` 及后续版本 |
| 已迁移到 V2 的库 | 校验已有历史，执行 V2 之后的待应用迁移 | 已有历史保留，追加新版本 |
| 已迁移到 V6 的库 | 校验已有历史，依次执行 V7–V10 与 V12 | 保留已有记录，追加各版本的 `SQL` 记录 |
| 已迁移到最新版本的库 | 校验通过，无迁移 | 不变 |
| 2026-04-21 软删除改造之前的极老库 | **不保证**：V2 需要已存在当前基础表/列（可能因缺列/表失败） | 见 §4.4 |

说明：

- V2 仅新增对象（`ALTER TABLE ... ADD COLUMN IF NOT EXISTS`、`ADD INDEX IF NOT EXISTS`、`CREATE TABLE IF NOT EXISTS`、`CREATE EVENT IF NOT EXISTS`），**不删除/不改写既有数据与对象**；不包含 `DROP`/`TRUNCATE`/数据回填。
- V2 在文件开头关闭当前会话的 Note 输出（MariaDB 11.4+ 用 `note_verbosity=0`，更早版本回退 `sql_notes=0`），避免“对象已存在”的提示被 Flyway 误显示为 WARNING；真实错误仍会失败并中止。
- V2 使用 MariaDB 的 `ADD COLUMN/INDEX IF NOT EXISTS` 语法（部署基线 MariaDB 11.4）；不适用于 MySQL 8。

### 4.4 适用边界（极老库）

- V2 的基线假设：库至少已具备 2026-04-21 软删除改造之后的结构（旧版 deploy schema 或已执行历史脚本的库）。
- 更早的 `testSql.sql` 时代数据库（缺 `is_deleted`、`start_date` 为 `DATE`、缺 `scoring_indicator_category` 等）：**不要直接交给 Flyway**。请优先从备份恢复或重建后导入数据；确需原地升级时，先备份，在隔离库按 [devDataTransfer/README.md](../../src/main/resources/db/devDataTransfer/README.md) 的顺序人工执行历史脚本，确认结构到 2026-06 状态后再由 Flyway 记录 V1 基线并执行待迁移版本。
- 历史脚本中的 `idx_sys_user_deleted_enabled` 索引名不会在 V2 中被重命名；功能不受影响，结构对比时需知悉该历史差异。

### 4.5 迁移文件说明

#### V1 `V1__baseline_schema.sql`

- 内容对应 `01-schema.sql` 中建库头部后的 V1 主体，包括 20 张表、索引、外键、20 条菜单、35 条角色菜单种子和 `update_project_status` 事件。
- 仅在空库（Flyway 判定 schema 为空）时执行；非空库通过 baseline 跳过。

#### V2 `V2__upgrade_from_legacy_deploy_schema.sql`

1. `project` 追加 13 列（提交/AI 评分/恶意规则），按 V1 列顺序使用 `AFTER`。
2. `scoring_record` 追加 `is_malicious` + `idx_project_user_malicious`。
3. `CREATE TABLE IF NOT EXISTS submission_record/submission_score`（定义与 V1 一致）。
4. `CREATE EVENT IF NOT EXISTS update_project_status`（已有事件不覆盖，保留自定义调度）。
5. 全程幂等；可安全重放（见 §8.2 手动重放验证）。

#### V3 `V3__ai_generation.sql`

- 新增 `ai_generation_run`（运行与幂等标识）、`ai_generation_call`（调用尝试与计量）和 `ai_budget_bucket`（频率及预算计数）。三张表以 `CREATE TABLE IF NOT EXISTS` 创建，保存审计和计量数据。

#### V4 `V4__rubric_levels.sql`

- 使用 `ADD COLUMN IF NOT EXISTS` 追加可空的 `scoring_indicator.rubric_levels` JSON 列。旧指标的分档为 NULL。

#### V5 `V5__ai_statistics_report.sql`

- 创建 `ai_statistics_report`，保存报告状态、冻结快照、成品和当前运行关联。外键限制直接删除被报告引用的项目和运行记录。
- 为 `ai_generation_run` 增加可空的 `report_id`、默认 0 的 `lease_token` 和报告索引。新表、字段和索引使用 `IF NOT EXISTS`，V4 既有数据无需回填。停用报告流程见 [AI 部署说明](../../deploy/README.md#停用与收尾)。

#### V6 `V6__project_peer_roster.sql`

新增 `project_peer_roster` 和 `project_peer_member`。无回填，存量项目沿用普通规则。备份和恢复须包含两表，恢复后核验成员归属、仅评审标记和已有评分。全体服务实例升级后再启用互评。旧后端无法阻止自评，已启用互评时应先暂停评分入口，保留名单及记录并前向修复，禁止靠删名单回退。

#### V7 `V7__ai_submission_grading.sql`

新增 `ai_submission_grade`（每个提交一个当前 AI 评分任务引用、输入摘要、状态、结果、错误码、重试标记与时间字段；`submission_id` 主键，`current_run_id` 唯一外键关联 `ai_generation_run`）。为 `submission_score` 增加可空 `ai_confidence DECIMAL(3,2)` 与 `ai_reasoning TEXT`。向 `sys_menu` 追加 `normal-submission`（提交作业，角色 `normal`）和 `scoring-submissions`（作业评分，角色 `scorer/admin/super_admin`）。全部使用 `IF NOT EXISTS`/`WHERE NOT EXISTS`/`INSERT IGNORE`，无数据回填。备份恢复须包含新表及新列；已有作业 AI 任务为运行态数据，升级停写窗口按任务租约清理。

#### V8 `V8__ai_settings.sql`

- 新增 `ai_settings`（单行，主键固定 `id=1`），保存 AI 总开关、四个功能开关、完整 Chat Completions 地址、模型、API Key 密文、各项每日 Token 预算、分钟请求上限、输出上限、超时、报告/作业后台任务的开关/线程数/租约/队列上限、修订号与最后修改人/时间。`updated_by` 可空外键关联 `sys_user(id)` 并在用户删除时置空。
- `api_key_ciphertext` 仅保存 AES-GCM 密文（`v1:` 前缀）；加密主密钥来自 `APP_SETTINGS_ENCRYPTION_KEY`（未设置时回退非默认占位值的 `JWT_SECRET` 派生）。升级/恢复环境时须保持主密钥一致，否则旧密文不可解密，需在界面重新填写 Key；不要把主密钥与数据库备份放在同一份不受控介质中。
- 向 `sys_menu` 追加 `super-ai-settings`（AI 配置，仅超级管理员，路径 `/super-admin/ai-settings`，组件 `super-ai-settings`）并授权 `super_admin`。使用 `CREATE TABLE IF NOT EXISTS`、`WHERE NOT EXISTS`、`INSERT IGNORE`，无数据回填；已有部署升级后界面配置为空，继续沿用原环境变量。
- 备份恢复须包含 `ai_settings`，且将其按敏感数据保护（虽为密文，但有密文与主密钥仍可能恢复 Key）。该表为运行配置，回退到不含 V8 的旧后端前应先停用全部 AI 功能并备份该表/确认旧后端不读取；Flyway 默认只前进，回退旧镜像需先恢复升级前数据库备份（见 `backup-restore.md`）。

#### V9 `V9__ai_feature_limits.sql`

为 `ai_settings` 增加 8 列。旧行沿用原来的统一输出和超时，输入上限保留 2000 和 20000 字符。原字段继续用于评分标准。无已保存配置时使用[环境变量和新默认值](../../deploy/README.md#ai-评分辅助)。部署前排空任务，备份配置并保留主密钥。回退应用前将草稿超时调回旧版范围（最多 25 秒），检查旧版共用的输出上限、租约和预算。保留 V9 的新增列及迁移记录，勿手工删除。

#### V10 `V10__submission_ppt_mode.sql`

为 `project` 增加 `submission_ppt_mode`，已有项目默认 `REQUIRED`。将 `submission_record` 的四个 `ppt_*` 字段改为可空，保留历史附件。部署前排空评分任务、暂停提交并备份数据库和对应的本地文件或存储桶对象。启动后核对 V10 成功记录、原项目模式和已有答辩材料。前后端均升级后再按项目启用选交或不收取。

旧版应用要求答辩材料完整。回退前须暂停提交及评分并核对新增作业。已有无答辩材料的记录时，须保全新增数据并使用兼容版本修复，不能直接恢复旧库覆盖新作业。

#### V12 `V12__classroom_projects.sql`

新增 `classroom` 与 `classroom_member` 保存教师管理的学生名单。`classroom_project` 与 `classroom_project_student` 记录课堂项目的评分方式，以及发布时确定的学生和作品组。`classroom_project_publication` 保存按教师隔离的发布结果，供响应丢失后重试。现有评审团和历史项目继续使用原有流程。V12 为普通账号登记课堂评分隐藏路由，为管理员教师补齐评分工作台菜单，实际作品范围由后端按项目核验。

先完成全部后端实例的迁移和升级，再发布班级入口。若需回退旧版，先暂停已发布课堂项目的学生提交和评分，继续保留 V12 表及历史记录，使用兼容版本恢复课堂流程。

### 4.6 手工执行迁移（应用启动之外）

**首选**：升级后端镜像并启动（Docker/LXC 均适用），Flyway 在应用启动时自动执行。日志中确认。以下为 B07 隔离验证时的日志示例，当前版本应包含 V2–V10 与 V12 的成功记录，旧日志示例仅展示 V1/V2。

```text
Flyway ... Database: jdbc:mariadb://.../gameeval (MariaDB 11.4)
Schema history table `gameeval`.`flyway_schema_history` does not exist yet
Creating Schema History table `gameeval`.`flyway_schema_history` with baseline ...
Successfully baselined schema with version: 1
Migrating schema `gameeval` to version "2 - upgrade from legacy deploy schema"
Successfully applied 1 migration to schema `gameeval`, now at version v2
```

或已是最新：

```text
Current version of schema `gameeval`: 2
Schema `gameeval` is up to date. No migration necessary.
```

**备选（不启动应用，先用 Flyway CLI 迁移）**：已实测使用官方镜像 `flyway/flyway:11.8`（Flyway OSS 11.8.1，内含 MariaDB 驱动；与应用 11.8.2 使用同一迁移文件）：

```bash
cd GameEvalSys-Backend
docker run --rm --network host \
  -v "$PWD/src/main/resources/db/migration:/flyway/sql:ro" \
  flyway/flyway:11.8 \
  -url='jdbc:mariadb://<db-host>:<port>/<db>?useUnicode=true&characterEncoding=utf8&allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Shanghai' \
  -user='<migration-user>' -password='<password>' \
  -locations=filesystem:/flyway/sql \
  -baselineOnMigrate=true -baselineVersion=1 \
  -baselineDescription='Baseline existing schema' \
  -cleanDisabled=true migrate
```

- 若从 `CT-APP`/管理机执行且 `CT-DB` 不可直连，请确保网络可达（LXC 中只有 `CT-APP` 可访问 3306）。
- 生产建议使用迁移专用账号（见 §4.7），并在命令行避免明文口令进入 shell 历史（使用环境变量/凭据文件；具体参数以所用 Flyway 版本为准）。
- 手动执行后启动应用时，若应用账号无 DDL 权限，请设置 `FLYWAY_ENABLED=false`（由迁移账号完成迁移）；若应用账号有 DDL 权限，保持默认即可（会显示 up to date）。
- 查看状态/修复：把上述命令末尾的 `migrate` 换成 `info` 或 `repair`。`info` 只读；`repair` 仅用于清理失败迁移记录（见 §7）。

### 4.7 数据库账号权限

| 场景 | 权限要求 | 说明 |
|---|---|---|
| 默认（Docker/LXC 模板） | 应用账号 `GRANT ALL PRIVILEGES ON gameeval.*` | 已实测包含 DDL 与 `EVENT`；非 SUPER 用户可创建事件。Flyway 以应用账号在启动时自动迁移 |
| 最小权限拆分（推荐用于高安全环境） | 迁移账号：`ALL` 或 `CREATE, ALTER, DROP, INDEX, REFERENCES, CREATE VIEW, SHOW VIEW, TRIGGER, EVENT` + 历史表 DML；运行账号：`SELECT, INSERT, UPDATE, DELETE` | 升级时先用迁移账号执行 Flyway CLI（或临时以迁移账号启动后端），再以 `FLYWAY_ENABLED=false` 启动运行账号的后端。若未来迁移含存储过程/函数，再补 `CREATE ROUTINE`/`ALTER ROUTINE`/`EXECUTE` |
| 只读/备份账号 | `SELECT`、`LOCK TABLES`、`SHOW VIEW`、`TRIGGER`、`EVENT` 等 | 仅用于备份/巡检，不能执行迁移 |

- Docker single：MariaDB 官方镜像的 `MARIADB_USER` 被授予 `MARIADB_DATABASE.*` 全部权限（`GRANT ALL`），可执行 Flyway。
- LXC：`deploy/lxc-multi-ct/README.md` 与 `ct-mariadb/README.md` 给出 `GRANT ALL` 与拆分账号两种方式。
- `SET GLOBAL event_scheduler` 需要 SUPER/SYSTEM_VARIABLES_ADMIN，**不在迁移中执行**，也不应依赖应用账号设置。

## 5. Docker 初始化与升级流程

### 5.1 全新安装（`deploy/docker-single/`）

1. 准备 `.env`（替换所有占位口令/密钥；`FLYWAY_ENABLED=true`）。
2. `docker compose --env-file .env up -d --build`。
3. MariaDB 数据目录为空时，entrypoint 自动导入挂载的 `../shared/mariadb/01-schema.sql`（创建 `gameeval` 库，导入 V1 和 V3+ 片段）；服务器以 `--event-scheduler=ON` 启动。
4. `backend` 启动时 Flyway 检测到已有 schema（无历史表）：记录 V1 基线，执行 V2 及后续幂等迁移，完成应用启动。
5. 验证（容器内）：

```bash
docker compose exec -T mariadb sh -c 'mariadb -uroot -p"$MARIADB_ROOT_PASSWORD" "$MARIADB_DATABASE"' <<'SQL'
SELECT COUNT(*) AS tables FROM information_schema.tables WHERE table_schema = DATABASE();
SELECT installed_rank, version, description, type, success FROM flyway_schema_history ORDER BY installed_rank;
SELECT EVENT_NAME, STATUS FROM information_schema.EVENTS WHERE EVENT_SCHEMA = DATABASE();
SELECT @@event_scheduler;
SQL
```

核对表包含 V12 引入的五张表与 `flyway_schema_history`。安装路径的历史含 `1 BASELINE` 及 V2–V10 与 V12 的成功记录，事件存在且 `event_scheduler=ON`。空库由 Flyway 建库时，V1 的记录类型为 `SQL`。

> 注意：MariaDB entrypoint 只在数据目录为空时导入 `01-schema.sql`；**已存在数据目录不会因更换 `01-schema.sql` 而自动升级**，升级走 §5.2。
> 若希望完全由 Flyway 建库（路径 B）：保持数据目录为空，先创建空 `gameeval` 库并授权（或临时移除 schema 挂载），启动后 Flyway 从 V1 执行至当前版本。三路结构等价由 §5.3 的集成测试验证。模板默认采用路径 A。

### 5.2 升级已有库（已有数据卷）

> 升级前先核对[待应用版本](#45-迁移文件说明)的停写、任务排空和回退要求。使用 RustFS 的部署必须保留[读端环境文件与 Compose 覆盖参数](../../deploy/rustfs/README.md#单机首次部署)。以下命令按默认单机模板编写。

1. **备份**：按 [备份/恢复手册](./backup-restore.md) 做逻辑备份并校验（`gzip -t`、`sha256sum`、`Dump completed`）；记录当前后端镜像 tag（`docker tag gameeval-backend:latest gameeval-backend:rollback`）。
2. **维护窗口**。完成停写和任务排空后停止后端。

   ```bash
   cd deploy/docker-single
   docker compose --env-file .env stop backend
   ```

3. **升级**：`docker compose --env-file .env up -d --build backend`（或先执行 §4.6 的 Flyway CLI 迁移，再启动后端）。
4. **检查日志**：`docker compose logs backend | grep -iE 'flyway|migrat|baseline|up to date'`，确认待应用版本全部成功。若失败，按 §7 处理。
5. **只读验证**：运行 §5.1 的验证 SQL；确认表数量、历史表、事件、`flyway_schema_history.success=1`；再做应用登录/只读接口冒烟。
6. **回退**：若升级失败且无法快速修复，停止后端 → 恢复升级前备份（恢复时注意 `flyway_schema_history` 也在备份内）→ 启动旧镜像（`docker tag gameeval-backend:rollback gameeval-backend:latest` 后 `docker compose up -d backend`）。不要删除 `./data/mariadb`。

> 不要直接使用 `docker compose restart` 来应用 `.env` 变化（需 `up -d` 重建容器）；纯配置变更见部署 README。

### 5.3 测试/CI（`deploy/test/`）

- `deploy/test/init-test-db.sh` 将 `01-schema.sql` 里的 `CREATE DATABASE ... gameeval` / `USE gameeval;` 改写为测试库名后导入；**B07 后仍可直接使用**（已实测）。
- CI（`.github/workflows/ci.yml`）执行静态门禁和临时目录自测。CI 与 `scripts/run-backend-tests.sh` 先用 `01-schema.sql` 初始化测试库，再执行 `./mvnw clean verify`。
- `com.eval.gameeval.integration.SchemaMigrationPathsTest` 使用一次性 MariaDB schema 校验三条安装和升级路径，对比列、类型、默认值、索引、外键、事件、菜单种子及旧数据，并检查 Flyway 重跑与迁移历史。
- 由旧 `sql.sql` 初始化的测试库（20 表、无事件和历史表）可在保留夹具的情况下迁移。Flyway 记录 V1 基线，经 V2 补建事件，再应用后续版本。
- `FLYWAY_ENABLED=false` 仅用于排障；测试默认启用 Flyway 以持续验证迁移链路。
- 本地可用 `./scripts/run-backend-tests.sh test -Dtest=SchemaMigrationPathsTest` 单独检查三条迁移路径。

## 6. LXC 初始化与升级流程

部署拓扑和各容器的配置见 [LXC 多 CT 部署手册](../../deploy/lxc-multi-ct/README.md)。

### 6.1 CT-DB 准备（全新安装）

1. 安装 MariaDB 11.4（与部署基线一致）。
2. 在 MariaDB 配置文件（如 `/etc/mysql/mariadb.conf.d/50-server.cnf`，具体路径按发行版）中设置并重启：

   ```ini
   [mysqld]
   event_scheduler = ON
   character-set-server = utf8mb4
   collation-server = utf8mb4_unicode_ci
   ```

   验证：`mariadb -uroot -p -e "SELECT @@version, @@event_scheduler;"`。
3. 创建应用/迁移账号（推荐先阅读 §4.7；模板默认 `GRANT ALL`）：

   ```sql
   CREATE DATABASE IF NOT EXISTS gameeval CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
   CREATE USER 'gameeval'@'10.10.10.%' IDENTIFIED BY '<strong-password>';
   GRANT ALL PRIVILEGES ON gameeval.* TO 'gameeval'@'10.10.10.%';
   FLUSH PRIVILEGES;
   ```

4. 初始化（路径 A，默认）：`mariadb -uroot -p < ct-mariadb/01-schema.sql`（创建 `gameeval` 库，导入 V1 和 V3+ 片段）。启动 `CT-APP` 后端时，Flyway 记录 V1 基线并执行 V2 及后续幂等迁移。
   - 或路径 B（空库交由 Flyway）：仅执行上面的 `CREATE DATABASE` + 授权，不导入 schema；启动后端时 Flyway 从 V1 执行至当前版本（应用账号需 DDL 和 `EVENT` 权限）。
5. 验证同 §5.1（`SHOW EVENTS`、`@@event_scheduler`、`flyway_schema_history`、表数量）。

### 6.2 升级已有 CT-DB

1. 在 `CT-DB` 上按 [备份/恢复手册](./backup-restore.md) 备份并校验；记录 `CT-APP` 当前镜像 tag。
2. 升级方式二选一：
   - **A. 应用启动自动迁移（默认）**：在 `CT-APP` 更新镜像并 `docker compose up -d --build backend`；后端以 `DB_USER` 启动，由 Flyway 执行待应用的迁移。确认日志与 §4.6 一致。
   - **B. 迁移账号先行**：在可访问 `CT-DB` 的管理机/CT-APP 上执行 §4.6 Flyway CLI（使用迁移账号），确认成功后再以 `FLYWAY_ENABLED=false`（运行账号仅 DML）启动后端；或临时用迁移账号启动后端完成迁移，再切回运行账号并保持 `true`（会校验 up to date）。
3. 验证：§5.1 SQL + 关键业务只读冒烟。
4. 回退：停止后端 → 恢复备份 → 回退旧镜像。LXC 不进行手工 DDL 修补；如确需修复，先备份并在隔离库演练。

### 6.3 LXC 账号与权限

- 建议（与模板一致）：`gameeval` 应用账号 `GRANT ALL ON gameeval.*`，可自动执行 Flyway；或按 §4.7 拆分迁移/运行账号。
- 不使用 root 作为应用运行账号；备份可使用独立账号或本机 root（限制来源）。
- 事件调度器以服务配置为准，不依赖应用账号执行 `SET GLOBAL`。

## 7. 迁移失败与恢复方案

### 7.1 原则

- **升级前必须备份**并校验；没有可恢复备份不动生产库。
- 迁移失败时 Flyway 会中止应用启动（fail-fast），在 `flyway_schema_history` 写入 `success=0` 的记录；MariaDB 的 DDL 非事务性，失败前已执行的语句**不会自动回滚**。
- V2 至 V12 的已发布迁移可在修复根因后重跑。不要手工删除历史表或直接改 `flyway_schema_history`。
- `flyway clean` 已禁用；任何情况下不要在共享/生产库执行 `DROP DATABASE`/`TRUNCATE`。

### 7.2 常见失败与处理

| 现象 | 原因 | 处理 |
|---|---|---|
| 应用启动失败：`Unable to obtain connection` / 权限错误 | 账号无连接/DDL/`EVENT` 权限，或数据库不可达 | 修复网络/凭据/授权（见 §4.7）；保持 `FLYWAY_ENABLED=true` 后重启 |
| `Migration ... failed`，`SQL State 42S02` 等 | 迁移 SQL 与当前库不匹配（极老库缺基础表/列）或手工改过结构 | 先判断库版本；极老库走 §4.4；备份后按 §7.3 修复并用 `repair` 清理失败记录 |
| `Validate failed: Migration checksum mismatch` | 已应用的迁移文件被修改 | **不要修改已发布迁移**；恢复原文件。若必须变更新增 V3+。仅在隔离/排练库可重建数据库 |
| `Migration ... failed` 后再次启动报 “failed migration” | 历史表存在 `success=0` 记录 | 修复根因 → 运行 `flyway repair`（清理失败记录）→ 重新 `migrate`（当前迁移可幂等补齐剩余变更）；见 §7.3 |
| 启动日志出现 `WARNING: Event 'update_project_status' already exists` | 旧版迁移/手工执行过 V2，Flyway 旧版本未抑制 Note | 当前 V2 已关闭当前会话 Note 输出（`note_verbosity`/`sql_notes`），正常不应出现；若出现且迁移 success=1，可忽略 |
| 回退后应用启动失败（新库结构 + 旧代码） | 旧代码不兼容新 schema | 优先恢复升级前备份后回退镜像；只回退镜像而不回退 schema 仅适用于兼容的增量（需要验证应用及数据库版本兼容） |
| `flyway_schema_history` 显示 `BASELINE` + V2 但业务表缺失 | baseline 发生在空库/非预期库，或连接到了错误的 schema | 核对 JDBC URL/DB_NAME 与账号权限；从备份恢复或重建环境。**不要**在已有错误数据的库上强行再次 baseline |

### 7.3 失败后修复步骤（已验证 `repair` 流程）

以脚本执行的迁移失败（`success=0`）为例：

1. 停止后端，保留日志与 `flyway_schema_history` 现场。
2. 定位根因（SQL 错误、缺表、权限、版本不匹配）；修复脚本/账号/环境。
3. 若失败的增量迁移只应用了部分 DDL，先核对已执行的变更并修复根因，再清理失败记录：

   ```bash
   # 将 <...> 替换为实际连接信息；Flyway CLI 镜像已实测
   docker run --rm --network host \
     -v "$PWD/src/main/resources/db/migration:/flyway/sql:ro" \
     flyway/flyway:11.8 \
     -url='jdbc:mariadb://<db-host>:<port>/<db>?...' -user='<migration-user>' -password='<password>' \
     -locations=filesystem:/flyway/sql -cleanDisabled=true repair
   ```

   `repair` 会移除失败的迁移记录（实测：`1,2` 成功记录保留，`3 success=0` 被移除），并提示“failed migration 的剩余影响可能仍需手工清理”。对 V2 而言，`IF NOT EXISTS` 使剩余影响可直接重跑。

4. 重新 `migrate`（或重启后端）：

   ```bash
   # 同 §4.6 的 CLI 命令，末尾 migrate
   ```

   实测：`repair` 后重新 `migrate` 显示 `Schema ... is up to date` 或成功补完；结构/数据校验通过。
5. 若无法确认残留影响或出现数据异常：停止写入 → 从升级前备份恢复（见 [备份/恢复手册](./backup-restore.md)）→ 回退旧镜像 → 事后复盘。
6. 恢复后验证：`flyway_schema_history` 无 `success=0`、表/列/索引/外键与 §8.1 快照一致、事件存在、关键行数与备份一致、应用只读冒烟通过。

> 说明：Flyway `repair` 也可修正历史表校验值（例如误改迁移文件后），但**不能让已执行的 DDL 回滚**；能否重跑取决于迁移幂等性。

## 8. 实际验证记录（2026-12-23，隔离环境）

环境：`gameeval-test-mariadb`（MariaDB 11.4.14，`127.0.0.1:13306`，隔离测试容器）、Redis 7；Spring Boot 3.2.5；Flyway 11.8.2（应用）/ Flyway CLI 11.8.1（`flyway/flyway:11.8` 镜像）；验证库均为独立临时库（`gameeval_verify_*`、`gameeval_mig_*`、`gameeval_flyway_*`），未动 `gameeval_test`，除 `clean verify` 使用共享隔离测试库 `gameeval_test`。命令中口令使用占位符/环境变量，实际本地测试使用 `deploy/test/` 的本地占位口令。

### 8.1 结构对比（旧库升级 vs 新库）

- 旧库 `gameeval_verify_old`：用 `git show HEAD:deploy/shared/mariadb/01-schema.sql`（旧版 18 表）建库 + 合成数据（3 用户、1 项目、2 小组、2 评分、4 明细、统计/评审组等）。
- 升级：以应用启动（`GameEvalApplicationTests`，`APP_ADMIN_INIT_ENABLED=false`）触发 Flyway：

```text
Successfully validated 2 migrations
Creating Schema History table `gameeval_verify_old`.`flyway_schema_history` with baseline ...
Successfully baselined schema with version: 1
Migrating schema `gameeval_verify_old` to version "2 - upgrade from legacy deploy schema"
Successfully applied 1 migration to schema `gameeval_verify_old`, now at version v2
Tests run: 1, Failures: 0, Errors: 0, Skipped: 0 / BUILD SUCCESS
```

- 对照库：
  - `gameeval_verify_schema`：用最终 `deploy/shared/mariadb/01-schema.sql` 初始化（20 表 + 种子 + 事件），再启动应用 → baseline V1 + V2。
  - `gameeval_verify_empty`：空库，应用启动 → 执行 V1 + V2（`1 SQL baseline schema`、`2 SQL upgrade ...`）。
  - `gameeval_mig_cli`：旧版 schema（git HEAD）+ Flyway CLI 11.8 迁移 → baseline V1 + V2 成功。
  - `gameeval_mig_new`：`01-schema.sql` 初始化但未跑 Flyway，用于对比 01-schema 本身。
- 结构对比方法：从 `information_schema` 导出归一化的 表（名称/引擎/排序规则）、列（顺序/类型/可空/默认值/额外属性/注释）、索引（唯一性/顺序/列）、外键（列/引用表/更新删除规则）、事件定义，排除 `flyway_schema_history`，逐行 `diff`。
- 结果：
  - `旧库升级后` vs `01-schema 初始化库`：**完全一致（IDENTICAL）**。
  - `旧库升级后` vs `空库 Flyway V1+V2`：**完全一致（IDENTICAL）**。
  - 旧库升级后 vs `01-schema 初始化（未跑 Flyway）`：**完全一致（IDENTICAL）**。
  - 旧库升级后 vs `sql.sql` 初始化的库（跑 V2 后）：一致（V2 补建事件）。

### 8.2 数据/约束保持与重复执行

- 升级前后行数：`sys_user=3`、`project=1`、`scoring_record=2`、`scoring_record_detail=4`、`sys_menu=20`、`sys_role_menu=35` 全部不变。
- 未发生 DDL 的 14 张表 `CHECKSUM TABLE` 升级前后**完全一致**。
- 旧数据 `project` 行保留，新列默认值正确：`allow_submission=0`、`enable_resubmit=1`、`malicious_rule_type='AUTO'`、`malicious_score_lower/upper=NULL`；`scoring_record.is_malicious=0`。
- 升级后约束测试（旧库升级实例）：
  - 合法插入 `submission_record`、`submission_score`、按默认值插入新 `project`：成功（exit=0）。
  - 重复 `submission_record(project_id,user_id)`：失败 `ERROR 1062 ... uk_submission_project_user`。
  - `submission_record` 无效 user/project、`submission_score` 无效 scorer：失败 `ERROR 1452` 外键约束。
  - `scoring_record` 不存在的 `(project_id,group_info_id)` 组合：失败 `ERROR 1452 ... fk_record_project_group_info`；重复 `(project_id,group_info_id,user_id)`：失败 `ERROR 1062 ... uk_project_group_user`。
- 重复执行 Flyway（对 `gameeval_verify_old`、`gameeval_verify_schema`、`gameeval_verify_empty` 再执行 `migrate`）：

```text
Current version of schema `gameeval_verify_old`: 2
Schema `gameeval_verify_old` is up to date. No migration necessary.
```

  三个库结构快照均**未变化**；`flyway_schema_history` 行内容/校验和未变化。
- V2 手动重放：用 `mariadb` 客户端直接执行 `V2__upgrade_from_legacy_deploy_schema.sql` 两遍，均 `exit=0`（无输出/无告警），结构与历史表**未变化**（证明 V2 自身幂等）。
- 失败/修复演练（隔离库 `gameeval_flyway_fail`，临时 V3 故意引用不存在的表）：
  - `migrate` 失败 → 历史表出现 `3 ... success=0`，V1/V2 保持成功；
  - `flyway repair` → 移除失败记录（剩余 `1,2`），提示可能需手工清理残留；
  - 移除故障脚本后再次 `migrate` → `Schema ... is up to date`。
  - 该演练未改动产品迁移文件。

### 8.3 全新库关键对象核对（仅用权威 schema）

- `01-schema.sql` 初始化 + 应用启动后：20 张业务表 + `flyway_schema_history`；`sys_menu=20`、`sys_role_menu=35`；事件 `update_project_status` 存在且 `STATUS=ENABLED`。
- 关键列/表：`scoring_record.is_malicious`、`idx_project_user_malicious`；`submission_record`（19 列）、`submission_score`（11 列、`dimension_scores`）；`project` 的 10 个提交/AI 配置列 + 3 个恶意规则列均存在。
- 实体映射核对：19 个实体类全部字段（含 `Project` 的提交/恶意字段、`SubmissionRecord`、`User` 软删除字段等）在权威 schema 中均有对应列；无缺失。
- 代码引用的全部表（`sys_user`、`sys_menu`、`sys_role_menu`、`scoring_standard`、`scoring_indicator_category`、`scoring_indicator`、`project`、`project_group_info`、`project_group`、`project_scorer`、`scoring_record`、`scoring_record_detail`、`submission_record`、4 张统计汇总表、`reviewer_group`、`reviewer_group_member`）均存在。

### 8.4 应用与测试在 Flyway 下的运行结果

以下为 V1/V2 阶段的历史记录。当时使用本地容器化 Maven 在隔离 MariaDB 与 Redis 上执行 `clean verify`。当前的仓库脚本与验证范围见 §5.3。

结果（日志摘要）：

```text
FlywayExecutor - Database: jdbc:mariadb://127.0.0.1:13306/gameeval_test ... (MariaDB 11.4)
Schema history table `gameeval_test`.`flyway_schema_history` does not exist yet
Successfully validated 2 migrations
Creating Schema History table `gameeval_test`.`flyway_schema_history` with baseline ...
Successfully baselined schema with version: 1
Migrating schema `gameeval_test` to version "2 - upgrade from legacy deploy schema"
Successfully applied 1 migration to schema `gameeval_test`, now at version v2
...
[INFO] Tests run: 57, Failures: 0, Errors: 0, Skipped: 0
[INFO] All coverage checks have been met.
[INFO] BUILD SUCCESS
```

- 后续测试上下文：`Current version of schema gameeval_test: 2` → `Schema gameeval_test is up to date. No migration necessary.`
- 原 `gameeval_test`（`sql.sql` 初始化）中 V2 仅补建事件；测试未受影响。
- `01-schema.sql` 初始化 + 应用启动（`gameeval_verify_schema`）、旧库升级（`gameeval_verify_old`）、空库（`gameeval_verify_empty`）三项应用启动测试均 `BUILD SUCCESS`（各 1 个上下文测试通过）。

### 8.5 `init-test-db.sh` / CI 兼容性

- 直接运行 `deploy/test/init-test-db.sh`（独立临时库 `gameeval_mig_init`，`mariadb:11.4` 容器 + `MARIADB_HOST=127.0.0.1`）：输出 `Initialized test database 'gameeval_mig_init' from /schema/01-schema.sql`，exit=0；当时结果 20 张业务表、20 条菜单、1 个事件（现行 schema 见 §3.2）。
- `deploy/test/init-test-db.sh` 依赖的 `CREATE DATABASE IF NOT EXISTS gameeval` 与 `^USE gameeval;` 在权威 schema 中保留；CI 初始化步骤无需修改。

## 9. 遗留风险与后续

1. **Flyway 版本覆盖**。升级 Spring Boot 时须核对其管理的 Flyway 版本以及 `flyway-core` 与 `flyway-mysql` 的一致性，并重跑迁移验证。
2. **V2 适用范围**：仅覆盖旧版本 deploy schema（2026-06 前后）及之后的完整/部分状态；2026-04-21 之前的极老库需先走历史脚本或重建。若线上存在未知的中间态/手工 DDL，升级前应先在隔离副本演练并对比结构。
3. **应用账号权限**：Docker/LXC 模板默认 `GRANT ALL`（含 DDL/`EVENT`），便于自动迁移；高安全环境宜按 §4.7 拆分迁移/运行账号，避免运行账号长期持有 DDL 权限。
4. **启动时自动迁移**：多实例同时发布时 Flyway 通过历史表锁串行化，但 DDL 仍会短暂阻塞；生产建议维护窗口、备份后执行，并监控启动日志/健康检查。`FLYWAY_ENABLED=false` 仅排障。
5. **事件调度器**：权威 schema 不执行 `SET GLOBAL`；必须确保 Docker `--event-scheduler=ON` 或 LXC `event_scheduler=ON` 持久化配置生效，否则数据库事件不执行（应用内状态纠偏仍在，但存在延迟）。
6. **历史脚本残留**：`sql.sql`、`testSql.sql`、`sqlScheduler*.sql`、`devDataTransfer/*.sql` 仍在仓库中（已加废弃说明/归档说明）；后续可评估删除，但需确认无外部脚本引用。`sqlScheduler.sql` 含重复事件定义，切勿再执行。
7. **索引名历史差异**：极老库按 `20260421_sys_user_isDelete.sql` 升级后索引为 `idx_sys_user_deleted_enabled`；V2 不做重命名（无功能影响），结构对比时需归一化。
8. **表排序规则随 MariaDB 版本**：MariaDB 11.4 下 `DEFAULT CHARSET=utf8mb4` 的表为 `utf8mb4_uca1400_ai_ci`；若未来迁移到不同大版本，全新安装与旧库升级后的表排序规则可能不同，跨库对比/升级前需评估；同一库内不要混用不同 `COLLATE`。
9. **`submission_score` 使用方式**：V7 起 AI 参考分以 `scorer_type='ai', is_final=0` 镜像写入，教师最终确认以 `scorer_type='teacher', is_final=1` 写入，最终成绩仍写 `submission_record.final_score`。AI 参考行不作为学生成绩来源；任务状态与当前版本以 `ai_submission_grade` 为准。
10. **隔离测试库**。旧测试库可能来自历史脚本。需要验证全新安装时使用独立的空库，避免重置其他开发者正在使用的库。
11. **CI 结构同步检查**：`deploy/shared/mariadb/check-schema-sync.sh` 已接入 `.github/workflows/ci.yml`（2026-12-23 合并后；尚未在真实 GitHub Actions 运行验证）。

## 10. 参考

- [ADR-0002：权威 Schema 与版本化迁移机制](../adr/0002-schema-authority-and-migrations.md)
- [ADR-0003：全新安装 Schema 的前向增量校验](../adr/0003-install-schema-increments.md)
- [备份、恢复与版本回退手册](./backup-restore.md)
- [共享 MariaDB 资产说明](../../deploy/shared/mariadb/README.md)
- [LXC CT-DB 说明](../../deploy/lxc-multi-ct/ct-mariadb/README.md)
- [历史脚本目录说明](../../src/main/resources/db/README.md)、[devDataTransfer 归档说明](../../src/main/resources/db/devDataTransfer/README.md)
- [部署总览](../../deploy/README.md)、[单机 Docker](../../deploy/docker-single/README.md)、[LXC 多 CT](../../deploy/lxc-multi-ct/README.md)
- 源码/配置：`pom.xml`、`src/main/resources/application.yml`、`src/main/resources/db/migration/`
