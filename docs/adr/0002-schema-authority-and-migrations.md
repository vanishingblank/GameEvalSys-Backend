# ADR-0002: 权威 Schema 与版本化迁移机制

- **状态**：Accepted
- **日期**：2026-12-23
- **决策者**：后端维护者（B07 / #31 交付；Lead 评审确认；备份/部署文档由 G01-B / #26 协同）
- **关联**：Issue #31、#26；代码基线 `master`（`deba2f4`，2026-12-23）；操作文档 [database-migration.md](../operations/database-migration.md)
- **影响范围**：`deploy/shared/mariadb/01-schema.sql`、`deploy/lxc-multi-ct/ct-mariadb/01-schema.sql`、`src/main/resources/db/migration/`、`src/main/resources/db/` 历史脚本、`pom.xml`、`application.yml`、`deploy/docker-single/`、`deploy/lxc-multi-ct/`、`deploy/test/`、CI 测试库初始化、备份/恢复演练

## 背景（Context）

2026-12-23 实测发现数据库初始化资产与主代码存在漂移，且没有版本化迁移机制：

1. **多套初始化脚本并存且互不一致**：
   - `deploy/shared/mariadb/01-schema.sql` 与 `deploy/lxc-multi-ct/ct-mariadb/01-schema.sql` 内容相同（18 张表），但落后于代码。
   - `src/main/resources/db/sql.sql` 较新（20 张表、菜单种子），但缺事件 `update_project_status`。
   - `src/main/resources/db/testSql.sql` 为更早的测试脚本（缺软删除/分类/恶意/提交配置，尾部还拼接 2026-03-12 拆分 `project_group` 的迁移，内部已不自洽）。
   - `src/main/resources/db/devDataTransfer/*.sql` 为 9 个历史手工增量脚本；其中 `20260423_*`、`20260612_*` 的变更尚未进入 deploy schema。
2. **旧版 deploy schema 相对当前代码缺失**（以 `git show HEAD:deploy/shared/mariadb/01-schema.sql` 实测对比 `sql.sql`/当前实体与 Mapper）：
   - `project` 缺 13 列：`allow_submission`、`submission_start_date`、`submission_end_date`、`submission_file_types`、`submission_ppt_types`、`submission_max_size`、`submission_ppt_max_size`、`submission_required`、`enable_ai_scoring`、`enable_resubmit`、`malicious_rule_type`、`malicious_score_lower`、`malicious_score_upper`；
   - `scoring_record` 缺 `is_malicious` 与 `idx_project_user_malicious`；
   - 缺 `submission_record`、`submission_score` 两张表；
   - 旧 deploy schema 有事件，`sql.sql` 初始化的库缺事件。
3. **部署环境升级无统一入口**：Docker 仅靠 MariaDB 数据目录为空时执行 entrypoint 初始化；已有库只能人工执行历史脚本，容易漏项、重复执行失败或造成环境漂移。
4. **运行环境基线**：MariaDB 11.4（Docker `mariadb:11.4`、LXC 原生 MariaDB 11.4）、Spring Boot 3.2.5、Java 17。
5. **并行约束**：`application.yml`/`application-test.yml`/`pom.xml`/CI 正由 B01 修改；测试库 `gameeval_test` 被其他任务共享；不得破坏 `./mvnw clean verify` 与既有 57 个测试。

## 决策（Decision）

### 1. 权威 Schema

- **`deploy/shared/mariadb/01-schema.sql` 是全新安装的唯一权威 Schema**：包含 `CREATE DATABASE IF NOT EXISTS gameeval ...`/`USE gameeval;`、20 张业务表、索引/外键、20 条 `sys_menu` + 35 条 `sys_role_menu` 种子、事件 `update_project_status`。它仍必须可直接被 MariaDB entrypoint、`deploy/test/init-test-db.sh` 与 LXC 手工导入执行。
- **`deploy/lxc-multi-ct/ct-mariadb/01-schema.sql` 为字节一致的同步副本**（`sha256` 相同）；提供 `deploy/shared/mariadb/check-schema-sync.sh` 校验副本一致，以及 `01-schema.sql` 主体 = Flyway `V1`。
- 表定义沿用 `ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`（不显式指定不同 `COLLATE`），避免与既有表混用排序规则；库创建保留 `utf8mb4 / utf8mb4_unicode_ci`。
- 历史脚本不删除，但**全部标记废弃/归档**：`src/main/resources/db/sql.sql`、`testSql.sql`、`sqlScheduler*.sql` 加废弃头；`db/devDataTransfer/*.sql` 由 [`devDataTransfer/README.md`](../../src/main/resources/db/devDataTransfer/README.md) 标为只读归档并记录历史顺序。它们不得再作为新环境初始化、测试库初始化或迁移基线。

### 2. 版本化迁移：引入 Flyway 11.8.2（覆盖 Spring Boot 管理版本）

- `pom.xml` 增加 `<flyway.version>11.8.2</flyway.version>` 与 `org.flywaydb:flyway-core`、`org.flywaydb:flyway-mysql`。
- `application.yml` 追加最小配置：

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

- 迁移文件：
  - `V1__baseline_schema.sql`：完整基线（= `01-schema.sql` 主体；不含 `CREATE DATABASE`/`USE`）。
  - `V2__upgrade_from_legacy_deploy_schema.sql`：旧版 deploy schema（及已跑部分历史脚本的库）→ 当前结构的**幂等**增量；适用边界与极老库处理见操作文档 §4.4。
- 迁移语义：
  - 空库：Flyway 执行 V1 + V2（V2 幂等无操作）。
  - 已有非空库（无历史表）：`baseline-on-migrate` 记为 V1 基线（跳过 V1）→ 执行 V2；旧 deploy schema 由 V2 补齐，已是最新的库 V2 无操作。
  - 已迁移库：校验通过后无操作；已发布迁移文件不可修改（checksum 校验）。
- V2 只做**新增型幂等 DDL**：`ADD COLUMN IF NOT EXISTS`（按 V1 列顺序 `AFTER` 对齐）、`ADD INDEX IF NOT EXISTS`、`CREATE TABLE IF NOT EXISTS`、`CREATE EVENT IF NOT EXISTS`；不删除/不改写数据与已有对象；开头仅关闭当前会话 Note 输出（MariaDB 11.4+ `note_verbosity=0`，更早版本回退 `sql_notes=0`），真实错误仍会失败。事件已存在时不覆盖（保留自定义调度）。
- 应用启动时自动迁移（Docker/LXC 默认 `FLYWAY_ENABLED=true`）；也可用 Flyway CLI（`flyway/flyway:11.8`，已验证）或临时设置 `FLYWAY_ENABLED=false` 由外部迁移；`FLYWAY_ENABLED=false` 仅限排障/特殊迁移。
- 迁移/应用账号需要 `gameeval.*` 上 DDL + `EVENT` 权限（`GRANT ALL ON gameeval.*` 已实测满足、无需 SUPER）；Docker/LXC 模板保持不变，高安全环境可按操作文档 §4.7 拆分迁移/运行账号。

### 3. 事件调度器

- 事件 `update_project_status` 由权威 schema、V1、V2 创建（`CREATE EVENT IF NOT EXISTS`）。
- **schema/迁移不执行 `SET GLOBAL event_scheduler`**：该语句需要 SUPER/SYSTEM_VARIABLES_ADMIN，且重启失效；若由非 SUPER 应用账号执行 Flyway 会导致迁移失败。调度器由部署层持久化配置开启：Docker Compose `--event-scheduler=ON`；LXC 在 MariaDB 配置中 `event_scheduler = ON`。应用内 `CacheMaintenanceScheduler` 仍作为状态纠偏双保险。

### 4. 全新库与升级后结构一致性

两条全新安装路径与一条升级路径最终结构必须一致：

- 路径 A：`01-schema.sql` 初始化 → 应用启动 Flyway baseline V1 + 幂等 V2；
- 路径 B：空库 → 应用启动 Flyway V1 + V2；
- 升级：旧 deploy schema 库 → baseline V1 + V2。

实测三者（含 `sql.sql` 初始化库跑 V2 后）的归一化结构（表/列顺序与类型/默认/注释/索引/外键/事件）完全一致；详见操作文档 §8。

## 备选方案与取舍（Alternatives）

| 方案 | 优点 | 缺点/风险 | 未采用原因 |
|---|---|---|---|
| **A. 权威 `01-schema.sql` + Flyway 11.8.2（baseline V1 + 幂等 V2）（已采用）** | 行业标准；版本历史/校验/锁/失败记录/`repair` 完整；应用启动自动升级；Docker/LXC/CI 同一套文件；两条初始化路径可验证一致 | 新增运行时依赖并覆盖 Boot 管理版本；应用账号需要 DDL+`EVENT`；启动时迁移失败会阻断启动；DDL 非事务需备份/维护窗口 | — |
| B. Flyway 9.22.3（Spring Boot 3.2.5 默认管理） | 不改版本、与 Boot 管理一致 | 实测对 MariaDB 11.4 告警“支持未测试”（官方仅到 10.11）；生产数据库版本高于工具官方支持 | 部署基线为 MariaDB 11.4，需官方支持版本（11.8.1+） |
| C. 自研 SQL 迁移执行器 + 版本记录表 | 无新增依赖；可完全控制权限/事件；实现简单 | 需自行实现校验、失败记录、并发锁、`repair`；运维与审计能力弱；仍是“重复造轮子” | Flyway 已可稳定落地且成本可控 |
| D. 只保留脚本 + 文档，不引入版本化工具 | 零运行时变更 | 仍靠人工执行；易漏项/重复执行失败；无法自动升级；与 Issue 目标“版本化迁移/基线”不符 | 无法解决漂移与升级一致性问题 |
| E. 应用启动时 `ddl-auto`/JPA 自动建表 | 无需脚本 | 项目为 MyBatis，无 JPA；无法管理种子/事件/索引/外键与数据迁移 | 不适用 |

## 后果（Consequences）

- **正面**：
  - 全新安装与旧库升级统一到一份权威 schema + 迁移；`V2` 可重复执行、升级旧库后结构与新库完全一致。
  - 部署升级自动化：更新后端镜像后 Flyway 自动检测并执行迁移，失败 fail-fast 且可 `repair` 后重跑。
  - 历史脚本明确废弃，避免继续误用；文档与检查脚本（`check-schema-sync.sh`）可防再次漂移。
  - 不破坏现有接口与测试：`mvn clean verify` 57 tests 全过。
- **负面/代价**：
  - `pom.xml` 引入 Flyway 11.8.2 并覆盖 Boot 管理的 9.22.3；未来升级 Spring Boot 需复核版本兼容。
  - 运行账号若自动迁移需持有 DDL + `EVENT`；高安全环境需拆分账号（多一步运维）。
  - 应用启动依赖 DB 可用且迁移成功；DDL 非事务性，失败时可能需要 `repair` 或恢复备份。
  - V2 依赖 MariaDB 语法（`ADD COLUMN/INDEX IF NOT EXISTS`、`note_verbosity`/`sql_notes`），不适用于 MySQL 8；部署基线为 MariaDB 11.4。
  - 极老库（2026-04-21 前）仍需历史脚本/重建，V2 不覆盖。
- **约束与必须遵守的规则**：
  - `deploy/shared/mariadb/01-schema.sql` 为唯一权威全新安装 schema；LXC 副本必须与其字节一致。
  - 已发布迁移文件（V1/V2/V3…）不可修改；结构变更必须新增 `V{N}__*.sql`，同步权威 schema、LXC 副本、测试夹具与文档，并做旧库/新库/重复执行验证。
  - 禁止直接改生产库结构或手工修补汇总表；升级前必须备份并校验。
  - `FLYWAY_ENABLED=false` 仅用于排障/特殊迁移，正常发布保持 `true`。
  - 事件调度器不得依赖 schema 中 `SET GLOBAL`；必须在部署层开启。
- **运维/迁移影响**：
  - Docker：首次安装仍由 entrypoint 导入 `01-schema.sql`；已有卷升级由新后端启动自动迁移；不要删除数据卷来“升级”。
  - LXC：`CT-DB` 导入权威 schema 或空库交由 Flyway；升级可自动（后端启动）或迁移账号先行；`event_scheduler=ON` 需写入 MariaDB 配置。
  - 测试/CI：`deploy/test/init-test-db.sh` 与 CI 继续引用 `01-schema.sql`，测试启动时 Flyway baseline + V2；`application-test.yml` 无需特殊配置。
  - 备份/恢复：升级前备份必须包含事件（`--events`）与数据；恢复后检查 `flyway_schema_history` 与事件状态（[backup-restore.md](../operations/backup-restore.md)）。
- **安全/合规影响**：迁移文件与 schema 不含凭据/生产数据；文档使用占位口令；账号权限建议按最小权限拆分；`clean-disabled=true` 防止误清库。

## 验证与证据（Verification）

验证日期 2026-12-23，隔离环境：`gameeval-test-mariadb`（MariaDB 11.4.14，`127.0.0.1:13306`）、Redis 7、Spring Boot 3.2.5、Flyway 11.8.2（应用）/ Flyway CLI 11.8.1；独立验证库 `gameeval_verify_old/_schema/_empty`、`gameeval_mig_*`、`gameeval_flyway_*`。完整命令与输出见 [database-migration.md](../operations/database-migration.md) §8，摘要：

1. **旧库升级**：用 `git show HEAD:deploy/shared/mariadb/01-schema.sql` 建旧库（18 表）+ 合成数据（3 用户、1 项目、2 小组、2 评分、4 明细、统计/评审组）→ 应用启动 Flyway：`Successfully baselined schema with version: 1` → `Successfully applied 1 migration ... now at version v2`；`BUILD SUCCESS`。
2. **数据与约束**：升级前后行数不变；14 张未发生 DDL 的表 `CHECKSUM TABLE` 完全一致；新列默认值正确（`allow_submission=0`、`enable_resubmit=1`、`malicious_rule_type='AUTO'`、`is_malicious=0`）；新表唯一键/外键（1062/1452）生效。
3. **结构一致**：归一化对比（表/列顺序与类型/可空/默认/注释/索引/外键/事件）→ 旧库升级后 == `01-schema.sql` 初始化库 == 空库 Flyway V1+V2 == `01-schema.sql` 未跑 Flyway == `sql.sql` 库跑 V2 后（均 IDENTICAL）。
4. **重复执行**：三个库再次 `migrate` 均 `Schema ... is up to date. No migration necessary.`，结构/历史表/数据不变；V2 原始 SQL 用客户端连续重放两遍 `exit=0`，结构不变。
5. **失败恢复演练**：隔离库临时 V3 故意失败 → 历史表出现 `success=0`；`flyway repair` 移除失败记录；移除故障迁移后 `migrate` 显示 up to date。
6. **应用/测试**：`./.work/run-be-tests.sh clean verify` → `Tests run: 57, Failures: 0, Errors: 0, Skipped: 0`、`BUILD SUCCESS`、JaCoCo 门禁通过；`gameeval_test`（旧 `sql.sql` 初始化）首次启动 baseline V1 + V2，后续上下文 up to date；`01-schema` 初始化库、旧库、空库的应用启动测试均通过。
7. **关键对象**：全新库存在 `scoring_record.is_malicious`、`idx_project_user_malicious`、`submission_record`、`submission_score`、`project.submission_*`/`enable_*`/`malicious_*`；19 个实体类的全部字段均在权威 schema 有对应列。
8. **未验证项/后续**：未在真实 LXC 环境执行（仅文档与隔离容器验证）；未在 MySQL 8 上验证（V2 为 MariaDB 语法）；未对多实例并发首次迁移做压测（Flyway 历史表锁机制 + 维护窗口建议）；CI 已加入 `check-schema-sync.sh` 结构同步门禁（`.github/workflows/ci.yml`，2026-12-23 合并后生效；尚未在真实 GitHub Actions 运行验证）。

## 回滚与演进（Rollback / Evolution）

- **应用回滚**：保留升级前备份与旧后端镜像；若新版本迁移失败或回退，停止后端 → 恢复升级前备份（含数据与事件）→ 启动旧镜像。V2 为新增型迁移，旧代码通常可兼容新增列/表，但不要假设“只回退镜像”总能成功；以备份恢复为可靠路径。
- **迁移失败**：见操作文档 §7（修复根因 → `flyway repair` → 重跑幂等 V2；或恢复备份）。禁止手工改 `flyway_schema_history`、`flyway clean`、删除数据卷。
- **版本演进**：
  - 后续结构变更新增 `V3+` 迁移；禁止修改已发布 V1/V2。
  - 升级 Spring Boot 时复核 Flyway 版本兼容性（`flyway-core`/`flyway-mysql` 同版本，是否继续覆盖 Boot 管理版本需实测）；若需更换迁移工具或调整基线策略，新增 ADR 取代本 ADR。
  - 若未来需要支持 MySQL 8 或多数据库，需评估独立迁移路径（V2 的 MariaDB 语法不可直接用于 MySQL），并新增 ADR。
  - 若事件调度策略调整（例如改为纯应用调度、移除数据库事件），需新增 ADR 并同步 schema/V1/V2 与部署文档。

## 参考（References）

- `deploy/shared/mariadb/01-schema.sql`、`deploy/lxc-multi-ct/ct-mariadb/01-schema.sql`、`deploy/shared/mariadb/check-schema-sync.sh`
- `src/main/resources/db/migration/V1__baseline_schema.sql`、`V2__upgrade_from_legacy_deploy_schema.sql`
- `src/main/resources/db/README.md`、`src/main/resources/db/devDataTransfer/README.md`
- `pom.xml`、`src/main/resources/application.yml`
- [docs/operations/database-migration.md](../operations/database-migration.md)
- [docs/operations/backup-restore.md](../operations/backup-restore.md)
- [deploy/shared/mariadb/README.md](../../deploy/shared/mariadb/README.md)、[deploy/lxc-multi-ct/ct-mariadb/README.md](../../deploy/lxc-multi-ct/ct-mariadb/README.md)
- [deploy/README.md](../../deploy/README.md)、[deploy/docker-single/README.md](../../deploy/docker-single/README.md)、[deploy/lxc-multi-ct/README.md](../../deploy/lxc-multi-ct/README.md)
- Issue #31（B07）、Issue #26（G01-B）、维护计划 `MAINTENANCE-PLAN.md`
