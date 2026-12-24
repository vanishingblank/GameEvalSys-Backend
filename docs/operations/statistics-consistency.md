# 统计一致性、异常标记与缓存一致性验证（B08 / Issue #32；Issue #46 补充项目级串行化）

> 适用版本：2026-12-23 维护计划 Wave 3（B08）。本文记录评分统计摘要、恶意标记（AUTO / THRESHOLD）、
> 缓存失效与异步重算的**验证矩阵、一致性口径、最终一致窗口、任务状态与重试现状、已验证/未覆盖项、发现的缺陷与修复状态**。
> 以源码与实测输出为准；未修复项已明确标注“未修”，不得视为已修复。
>
> **2026-12-24 更新（Issue #46）**：同项目统计摘要重建已通过项目行锁（`SELECT ... FOR UPDATE`）串行化，
> 并发 DELETE/INSERT 摘要表死锁已修复（见 §6.1 D4）；§6.2 保留仍未修复/已知限制（异步重建失败仅日志/无重试、
> 无独立任务状态与手工重建入口、恶意任务无去重等）。§5 测试计数随新增用例更新。

## 1. 范围与关键组件

互评项目的个人进度仅计本人可评范围内的不同目标组，零分有效。已有互评任务时，个人概览跳过普通项目缓存。互评的个人项目详情、小组与记录按当前权限取值，名单提交成功后失效项目和成员相关缓存。项目级统计仍基于实际评分和原异常规则。

| 组件 | 职责 |
|---|---|
| `service/impl/ScoringRecordServiceImpl` | 评分提交/修改（事务内校验与写入、THRESHOLD 即时标记、AUTO 事务内离群标记）；`afterCommit` 清缓存并触发重算 |
| `service/impl/ProjectStatisticsSummaryRebuildService` | 按项目从原始评分记录重建项目/小组/指标/评委分布摘要表并清项目统计缓存（`@Async` 异步入口 + 同步事务方法）；同项目重建以 `ProjectMapper.lockProjectByIdForUpdate` 锁定项目行（`SELECT ... FOR UPDATE`）串行化 |
| `service/impl/ProjectMaliciousRebuildTaskService` | 按 AUTO（MAD）或 THRESHOLD 规则重算 `scoring_record.is_malicious`，维护 Redis 任务状态，刷新摘要 |
| `service/impl/ProjectStatisticsServiceImpl` | 统计查询（优先摘要表，缺失时实时回退）、用户打分概览、平台趋势、导出（明细 CSV/Excel、异常记录 Excel） |
| `util/ProjectCacheUtil` / `ScoringRecordCacheUtil` / `ScoringOverviewCacheUtil` | 项目统计 `project:statistics:{projectId}`、打分页 `scoring:record:page:{projectId}:{userId}:*`、用户概览 `scoring:overview:user:{userId}`、任务状态 `project:malicious:rebuild:task:{projectId}` |
| `mapper/ScoringRecordMapper` / `ProjectMapper` | 统计/离群/分布查询与标记更新（注解 SQL）；`ProjectMapper.lockProjectByIdForUpdate` 项目行锁；`ProjectStatisticsSummaryMapper` 摘要表读写 |
| `init/CacheMaintenanceScheduler` | 定时项目状态纠偏与缓存预热（`app.cache.scheduler.enabled`，测试环境关闭） |

## 2. 一致性口径（已验证）

摘要与统计接口、导出使用同一套口径（`StatisticsOracle` 在测试侧从 `scoring_record` + `scoring_record_detail` 独立重算）：

- **均分**：`sum / count`，中间计算 6 位小数 `HALF_UP`，入库/展示保留 2 位 `HALF_UP`（`BigDecimal`，不使用 `double`）。
- **标准化分**：评委样本数 ≥ 2 时 `raw - 评委均分 + 总体均分`（项目/小组维度用项目总分均分；指标维度用该指标均分），否则取原始分；结果保留 2 位。
- **异常样本**：`scoring_record.is_malicious = 1`；`abnormal_count` = 异常样本数，`valid_sample_size = sample_size - abnormal_count`。
- **处理后均分**：仅统计非恶意样本的标准化均分；若全部样本异常则退回标准化均分。
- **指标维度**：`total_abnormal_count` 当前等于 `abnormal_count`（同一口径）。
- **评委分布**：每位评委原始总分 `min`/`max`/`count`，区间文本 `min-max分` 或 `x分`；按 `user_id` 排序。
- **恶意规则**：
  - `THRESHOLD`：`total_score < lower || total_score > upper` 判恶意（**严格不等号**，恰好等于上下界不判）；`lower > upper` 或任一边界缺失时回退 AUTO 并记录 WARN。
  - `AUTO`：单侧低分规则。每组样本数 < 4 不判定；`median`、`MAD = median(|x - median|)`、`threshold = max(3 * 1.4826 * MAD, max(|median| * 0.05, 0.50))`、`lowerBound = median - threshold`；仅 `x < lowerBound` 判恶意（严格小于；高分不判恶意）。
- **统计接口与导出**：`getProjectStatistics` 摘要表非空时读摘要（缓存 120s），为空时实时回退（同一公式）；`exportProjectData`（CSV/Excel）与 `exportAbnormalScoringRecords` 直接读原始记录与 `is_malicious`，异常导出行数 = 摘要 `abnormal_count` = DB `is_malicious=1` 行数（见 B08-STAT-07）。
- **删除口径**：业务未提供删除评分接口；测试以 DB 级删除（级联明细）+ 手工/事件重算验证摘要可收敛（B08-STAT-06），`ProjectMaliciousRebuildTaskService` 在项目无评分时也会删除旧摘要行（B08-MAL-06）。

## 3. 写路径与缓存一致性

评分 `submitScore` 在事务提交后（`afterCommit`）依次执行，失败彼此隔离（`runAfterCommitSafely`）：

1. 清 `scoring:record:page:{projectId}:{userId}:*`（按前缀 SCAN，覆盖 `all/0/1` 筛选与全部分页）；
2. 清 `scoring:overview:user:{userId}`；
3. 清 `project:statistics:{projectId}`；
4. 触发 `ProjectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummaryAsync(projectId)`；
5. 仅 AUTO 规则触发 `ProjectMaliciousRebuildTaskService.rebuildProjectMaliciousFlagsAsync(projectId, "AUTO", null, null)`。

结论（已验证）：

- **事务回滚 / 校验失败**：`afterCommit` 不执行 → 缓存保持原样、摘要不变、无任务状态键（B08-CACHE-04/05，B02 既有测试保持通过）。
- **提交成功**：三类缓存立即失效（调用线程内同步完成）；失效范围仅限当前 `projectId + userId` 前缀与当前项目统计键，不误删其他用户/项目缓存（B08-CACHE-01/02）。
- **重建结果**：打分页（含 `isMalicious` 筛选、分页，按 `update_time DESC`）、用户概览、项目统计再次读取时与 DB/摘要一致（B08-CACHE-01/03/06）。
- **AUTO 写路径**：事务内先按最新已提交同组评分标记当前记录（`FOR UPDATE` 锁定读），提交后恶意任务再全项目重算并同步刷新摘要；边界 19.00 不判恶意（B08-MAL-07/08）。

## 4. 异步重算、任务状态与最终一致窗口

### 4.1 任务状态键（Redis）

- 键：`project:malicious:rebuild:task:{projectId}`，TTL `PROJECT_MALICIOUS_REBUILD_TASK_TTL = 600s`（`RedisKeyUtil`）。
- 字段：`projectId`、`status`（`RUNNING` / `SUCCESS` / `FAILED`）、`message`、`retryCount`、`updatedAt`。
- `RUNNING`（`retryCount=0`）在任务开始时写入；每次成功尝试后写入 `SUCCESS`（`retryCount=1` 或 `2`）；两次尝试均失败写入 `FAILED`（`retryCount=2`，`message` 为最后一次异常信息）。
- **无独立“统计摘要重建任务”状态键**；统计汇总重建失败只能通过日志（`【统计汇总】项目统计汇总重建失败: projectId=...` 或 `runAfterCommitSafely`/`SimpleAsyncUncaughtExceptionHandler`）诊断。
- 任务状态没有 HTTP 查询接口（仅 `ProjectCacheUtil.getProjectMaliciousRebuildTaskStatus` 内部可读），运维需查 Redis 或日志。
- 任务状态非持久队列，进程重启/Redis 过期即丢失；不保证重启后自动恢复。

### 4.2 重试与恢复现状

- `ProjectMaliciousRebuildTaskService` 对同一任务最多尝试 2 次（`attempt=1..2`），失败时记录 WARN（含 `projectId`、`attempt` 与异常栈），最终 `FAILED`；标记与摘要刷新在每次尝试中**整体重做**（幂等）。
- 恶意任务内**同步**调用 `rebuildProjectStatisticsSummary` 刷新摘要（本次修复，见 §6），因此 `SUCCESS` 表示“恶意标记 + 统计摘要均已刷新”；摘要刷新失败会触发重试并最终体现为 `FAILED`（B08-UNIT-22/23、B08-FAIL-02）。
- 评分 `afterCommit` 触发的 `rebuildProjectStatisticsSummaryAsync` 自身**无重试**（Issue #46 未增加重试；同项目摘要重建已由项目行锁串行化，不再因并发 DELETE/INSERT 摘要表死锁而失败）；失败仍由 `ProjectStatisticsSummaryRebuildService` 记录 ERROR 日志（含 `projectId` 与堆栈），或由 `SimpleAsyncUncaughtExceptionHandler` 记录；不影响已提交评分与缓存失效（B08-FAIL-01/02）。
- **手动重建入口**：无 HTTP 端点。可用入口为服务层 `ProjectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(projectId)` / `rebuildProjectStatisticsSummaryAsync(projectId)`、`ProjectMaliciousRebuildTaskService.rebuildProjectMaliciousFlagsAsync(...)`（需在应用内调用/排障脚本）；启动回填 `ProjectStatisticsSummaryInitializer` 仅在四张摘要表**全部为空**时执行（且 `app.statistics.summary.backfill.enabled` 默认 true），不能用于修复局部过期摘要。
- 故障解除后的恢复：
  - 任务重试：第 1 次失败、第 2 次成功 → `SUCCESS`（`retryCount=2`）（B08-UNIT-20）；真实库路径 `B08-ASYNC-02/03` 在 Issue #46 串行化后要求首次尝试即成功（`retryCount=1`、无“准备重试”日志），仍覆盖最终 `SUCCESS` 收敛。
  - 真实服务正常/再触发：后续评分提交、项目规则变更（`ProjectServiceImpl.updateProject` 在规则变化时 afterCommit 触发恶意重算）会重新触发重算并收敛（B08-ASYNC-01/02/03）。
  - `@MockBean` 故障注入场景不写摘要表，因此验证的是“主流程不受影响 + 状态/日志可诊断 + 接口回退实时口径正确”，不验证真实重建恢复。

### 4.3 最终一致窗口（实测，非 SLO）

- 写路径返回时：缓存失效已完成（同步）；摘要与恶意标记可能仍是旧值。
- 实测（隔离 MariaDB + Redis，`B08-ASYNC-01/02`，见日志 `[B08-ASYNC-xx]` 行；多次运行随数据库/主机负载波动）：
  - THRESHOLD 新增评分：提交返回 → 摘要更新为 7 样本，实测约 **55–201ms**；
  - AUTO 第 4 条评分：提交返回 → 任务 `SUCCESS` 且标志/摘要收敛，实测约 **49–305ms**（两次后台摘要重建：afterCommit 统计重建 + 恶意任务同步摘要刷新）。
- 该窗口取决于任务线程池与数据库负载，**不构成 SLA**；调用方若需强一致，应在写后轮询摘要样本数/任务状态或直接读取原始记录。测试使用有界轮询（15–20s 超时）与稳定性确认，不使用固定睡眠。

## 5. 验证矩阵与测试清单

### 5.1 新增测试（51 个，全部通过；B08 原 46 个 + Issue #46 新增 5 个）

| 类型 | 测试类 | 数量 | 覆盖要点 |
|---|---|---|---|
| 单元/契约 | `statistics/StatisticsCacheKeyContractTest` | 6 | Redis 键格式/TTL（统计 120s、任务 600s、打分页 300s、概览 120s）、前缀 SCAN 清理、空键/Redis 异常降级、精确键删除 |
| 单元/契约 | `statistics/MaliciousRebuildTaskContractTest` | 14 | 状态机（`RUNNING→SUCCESS/FAILED`、`retryCount`）、重试 2 次、THRESHOLD 边界与非法阈值回退 AUTO、AUTO 样本数/下界严格小于/高分不判/阈值下限 0.50、所有分支刷新摘要、摘要失败重试与 `FAILED`、日志含 `projectId/attempt` |
| 集成（真实库+Redis，同步执行器） | `integration/statistics/StatisticsSummaryConsistencyIntegrationTest` | 7 | 固定数据集摘要黄金值 + oracle 全字段比对、重复重算幂等、摘要路径 vs 实时回退口径一致、新增/修改/DB 级删除后摘要更新、导出 CSV 明细与异常 Excel 口径一致 |
| 集成（同上） | `integration/statistics/StatisticsCacheConsistencyIntegrationTest` | 6 | 三类缓存失效与重建、失效范围隔离、旧统计缓存不串读、校验失败零变更且缓存/摘要不变、外层事务回滚不触发 `afterCommit`、概览进度（0/2→1/1） |
| 集成（同上） | `integration/statistics/MaliciousRuleIntegrationTest` | 8 | THRESHOLD 标记 + 摘要 + 任务状态、上下界严格不等、非法阈值回退 AUTO（含 WARN 日志）、AUTO 离群/边界/多组、无离群清空旧标记后摘要刷新、无评分数据清理旧摘要、AUTO 写路径事务内标记 + afterCommit 收敛、5 样本 19.00 边界 |
| 集成（真实异步 + 轮询） | `integration/statistics/AsyncRebuildConsistencyIntegrationTest` | 5 | 真实异步最终一致窗口（THRESHOLD/AUTO，AUTO 写路径 `retryCount=1` 且无重试/摘要失败日志）、任务状态/TTL；B08-ASYNC-03 4 线程×3 轮共 12 次并发直接摘要重建全部成功、0 死锁/异常，并发 AUTO 任务 `retryCount=1` 且无“准备重试”；B08-ASYNC-04 持项目行锁期间 2 个重建线程均阻塞（bounded wait 未完成）、释放后全部完成且无重复行；B08-ASYNC-05 3 并发评分写入 + 2 并发直接重建交错，无异常，最终 9 样本/3 异常/11 行与 oracle 一致 |
| 单元/契约 | `statistics/ProjectStatisticsSummaryRebuildContractTest`（Issue #46 新增） | 3 | 项目行锁为事务首条 SQL（先于评分读取、摘要 DELETE/upsert、清缓存）；`projectId=null` 或锁查询返回 `null`（项目不存在/已逻辑删除）跳过重建且无任何读写；项目存在但无评分时获锁后仍清理旧摘要并清缓存 |
| 集成（`@MockBean` 故障注入，同步执行器） | `integration/statistics/AsyncRebuildFailureIntegrationTest` | 2 | 统计重建抛异常：主流程已提交、缓存已清、日志含 `projectId`/动作/异常、THRESHOLD 无任务键、AUTO 任务 `FAILED(retryCount=2)`、摘要缺失时接口回退实时口径正确 |

测试夹具：`src/test/resources/db/statistics-fixtures.sql` + `statistics-fixtures-cleanup.sql`，固定 ID 段 **9300+**（标准/指标 9301–9303、小组 9311–9314、项目 9301 THRESHOLD [6.00,24.00] / 9302 AUTO、评分记录 9301–9318、合成评审用户 9301）；`@Sql` 每方法前重建，`@AfterEach` 按外键顺序清理并删除 9300+ Redis 键（`project:statistics:9301/9302`、`project:malicious:rebuild:task:9301/9302`、`scoring:record:page:93*`、`scoring:overview:user:*`）。每个测试类独立于既有评分测试（9001+）与认证测试（9005+/DB 独立）ID 段。

### 5.2 运行命令与结果

```bash
# 历史：B08 原 46 个新增测试（2026-12-23，日志 .work/w3-stats-run4.log）
#   REPO_DIR=/root/gameeval-sys/.work/wt-backend-stats TEST_DB=gameeval_w3_stats REDIS_DB=6 \
#     /root/gameeval-sys/.work/run-be-tests.sh test \
#     -Dtest='StatisticsSummaryConsistencyIntegrationTest,StatisticsCacheConsistencyIntegrationTest,MaliciousRuleIntegrationTest,AsyncRebuildConsistencyIntegrationTest,AsyncRebuildFailureIntegrationTest,StatisticsCacheKeyContractTest,MaliciousRebuildTaskContractTest'
#   → Tests run: 46, Failures: 0, Errors: 0, Skipped: 0；BUILD SUCCESS

# Issue #46 相关新增/调整测试（8 个：3 单元/契约 + 5 真实异步集成；日志 .work/pr-logs/followup-be-b08-stage-tests4.log）
REPO_DIR=/root/gameeval-sys/.work/followup/be-b08 /root/gameeval-sys/.work/run-be-tests.sh test \
  -Dtest='ProjectStatisticsSummaryRebuildContractTest,AsyncRebuildConsistencyIntegrationTest'
# → Tests run: 8, Failures: 0, Errors: 0, Skipped: 0；BUILD SUCCESS

# 全量验证（Issue #46 分支 fix/backend-b08-summary-lock，基于 origin/master a675262；隔离测试库 gameeval_test + Redis DB 1）
REPO_DIR=/root/gameeval-sys/.work/followup/be-b08 /root/gameeval-sys/.work/run-be-tests.sh clean verify
# → Tests run: 285, Failures: 0, Errors: 0, Skipped: 0；JaCoCo 门禁通过（行覆盖 66.05% = 4,833/7,317，分支 50.82%，指令 68.46%）；BUILD SUCCESS（日志 /root/gameeval-sys/.work/pr-logs/followup-be-b08-verify.log）
```

## 6. 发现的问题与修复状态

### 6.1 已修复（均有测试证明“修复前失败、修复后通过”）

| 编号 | 问题与根因 | 影响 | 修复 | 验证 |
|---|---|---|---|---|
| D0 | `ProjectStatisticsSummaryRebuildService.toInteger` 未处理 `Boolean`：MariaDB JDBC 将 `tinyint(1)` 的 `is_malicious` 映射为 `Boolean`，`parseInt("true")` 失败后返回 `0` | **摘要重建**中 `abnormal_count` 恒为 0、`valid_sample_size` 恒等于 `sample_size`、`processed_average_score` 从不剔除异常样本；而 `ProjectStatisticsServiceImpl` 的实时回退已处理 `Boolean`，导致摘要路径与回退路径口径不一致（摘要优先时统计接口返回错误异常数/处理后均分） | 在 `ProjectStatisticsSummaryRebuildService.toInteger` 增加 `Boolean → 1/0` 分支 | B08-STAT-01/03/05/07；修复前 8 个摘要/恶意测试失败（`abnormal_count=0`、`processed=normalized`） |
| D1 | THRESHOLD 分支标记后只清缓存、未触发摘要刷新（直接 `return`） | 阈值重算改变恶意标记后，摘要表旧异常数/处理后均分持续生效；统计接口优先读摘要 → 返回过期统计 | `ProjectMaliciousRebuildTaskService` 在 THRESHOLD 分支同步调用摘要重建 | B08-MAL-01/02、B08-UNIT-10 |
| D2 | AUTO 分支仅在“找到恶意记录”后才触发摘要重建；无离群（清空旧标记）与项目无评分数据分支不刷新摘要 | 旧标记被清空后摘要仍保留旧异常数/处理后均分；项目评分清空后摘要表残留旧小组/指标/评委行 | 在空数据与无离群分支同样同步刷新摘要（空数据时重建会删除旧摘要行） | B08-MAL-05/06、B08-UNIT-18/19 |
| D3 | 恶意任务以 `rebuildProjectStatisticsSummaryAsync` 异步触发摘要重建：任务 `SUCCESS` 不代表摘要已完成；摘要重建失败被静默丢弃，任务仍显示 `SUCCESS`，无法诊断/重试 | Issue #32 验收“异步重算失败可诊断、可恢复”不满足；`SUCCESS` 语义不可信 | 改为在任务内同步调用 `rebuildProjectStatisticsSummary`（`refreshStatisticsSummary`），失败进入任务重试并最终 `FAILED`；`SUCCESS` 表示标记+摘要均已刷新；同时避免额外异步跳数 | B08-UNIT-22/23、B08-FAIL-02、B08-MAL-01/04 |
| D4（Issue #46） | 同项目并发摘要重建无互斥：多个事务同时 `DELETE`+`INSERT` 摘要表可触发 MariaDB `DeadlockLoserDataAccessException`；`rebuildProjectStatisticsSummaryAsync` 无重试；AUTO 写路径同时触发“评分 afterCommit 异步摘要重建”与“恶意任务同步摘要重建” | 并发重建出现死锁牺牲者（直接调用抛异常、异步仅日志）；旧 `B08-ASYNC-03` 只能“允许死锁牺牲者”并依赖任务重试收敛，无法证明不再死锁 | `ProjectMapper` 新增 `lockProjectByIdForUpdate`（`SELECT id FROM project WHERE id=? AND is_deleted=0 FOR UPDATE`），`rebuildProjectStatisticsSummary` 事务首位调用；项目不存在/已逻辑删除（返回 null）跳过，保持既有语义。`@Async` 为最外层代理，异步线程的 `@Transactional` 开启事务、自调用复用同一事务，项目行锁随异步事务提交/回滚释放；恶意任务经注入代理同步调用进入独立事务。同项目重建串行；不同项目在项目行锁层面不互斥（摘要表共享索引上的并发/间隙锁未单独实测，残余风险见 §6.2 第 11 项） | B08-ASYNC-03（4 线程×3 轮并发直接重建全部成功、0 死锁/异常；并发 AUTO 任务 `retryCount=1` 且日志无“准备重试”）、B08-ASYNC-04（持项目行锁期间 2 个重建线程等待项目行锁而被串行化、bounded wait 未完成，释放后全部成功且无重复行）、B08-ASYNC-05（3 并发评分写入 + 2 并发直接重建交错，无异常，最终 9 样本/3 异常/11 行与 oracle 一致）、B08-ASYNC-02（AUTO 写路径 `retryCount=1`、无重试/摘要失败日志）、B08-SUM-01/02/03（锁为事务首条 SQL、null/不存在跳过、空项目清摘要） |

变更文件（仅允许范围）：

- `src/main/java/com/eval/gameeval/service/impl/ProjectStatisticsSummaryRebuildService.java`（D0）
- `src/main/java/com/eval/gameeval/service/impl/ProjectMaliciousRebuildTaskService.java`（D1/D2/D3）

未改动评分提交主流程事务/校验语义、SecurityConfig、Auth、Schema、Flyway、pom 与既有测试断言。

**Issue #46（D4）变更文件与设计边界**：

- `src/main/java/com/eval/gameeval/mapper/ProjectMapper.java`（新增 `lockProjectByIdForUpdate`）
- `src/main/java/com/eval/gameeval/service/impl/ProjectStatisticsSummaryRebuildService.java`（事务首位项目行锁与事务/锁边界注释）
- `src/test/java/com/eval/gameeval/integration/statistics/AsyncRebuildConsistencyIntegrationTest.java`（调整 B08-ASYNC-02/03，新增 B08-ASYNC-04/05）
- `src/test/java/com/eval/gameeval/statistics/ProjectStatisticsSummaryRebuildContractTest.java`（新增，B08-SUM-01/02/03）
- 文档：`docs/operations/statistics-consistency.md`、`ARCHITECTURE.md` §7.1/§7.2、`README.md`、`AGENTS.md`

事务/锁边界与副作用：

- **锁时机**：`lockProjectByIdForUpdate` 必须是重建事务内第一条 SQL。REPEATABLE READ 下普通 SELECT 才建立 read view，锁定读不会；先获锁再读取可保证摘要快照包含获锁前所有已提交评分写入；获锁后新提交的评分写入会触发各自重建并排在当前事务之后。
- **释放**：同步入口由 `@Transactional` 事务提交/回滚释放；异步入口由异步线程上的 `@Transactional` 事务释放（`@Async` 位于最外层，自调用复用同一事务；测试同步执行器下若在调用方事务内执行则加入该事务）；恶意任务同步调用经注入代理进入独立事务释放；`ProjectStatisticsSummaryInitializer` 逐项目走同一同步入口。
- **副作用（已知、可接受）**：重建事务持有项目行排他锁期间，引用 `project` 的子表写入（评分 `scoring_record`、`project_group`、`project_scorer`、`submission_record` 等，InnoDB 外键校验需对父项目行取共享锁）以及项目编辑（`updateProject` 会更新 `project` 行）都会短暂等待重建提交。该等待发生在项目行锁层面，**不同项目在项目行锁层面不互斥**；但摘要表共享索引上的并发/间隙锁未单独实测，大项目/长重建场景下的 `innodb_lock_wait_timeout` 未验证（残余风险见 §6.2 第 11 项）。锁序说明：重建自身只持项目行锁、不获取 `project_group` 等锁；既有代码中评分写入先锁 `project_group` 再经外键校验等待父项目行共享锁，`updateProject` 先更新 `project` 行再操作 `project_group` 等子表，二者存在既有锁序反转——**非本 PR 引入，本 PR 未修复该既有锁序问题**。本 PR 测试未观测到新死锁；并发评分写入与重建交错由 `B08-ASYNC-05` 实测。
- **未做**：未给 `rebuildProjectStatisticsSummaryAsync` 增加事务外重试；未引入 Redis/分布式锁组件；未实现任务去重与摘要重建任务状态键（仍见 §6.2）。

### 6.2 未修复 / 已知限制（如实记录，不计为已修复）

1. **同项目并发摘要重建死锁（历史问题，已在 Issue #46 修复；保留记录与剩余限制）**：历史问题：同项目并发摘要重建无互斥/去重或重试，多个事务同时 `DELETE`+`INSERT` 摘要表可触发 MariaDB `DeadlockLoserDataAccessException`（实测：4 个并发 AUTO 触发，日志 `.work/w3-stats-run3.log` 第 9817 行等）；AUTO 写路径会同时触发“评分 afterCommit 统计异步重建”和“恶意任务同步摘要重建”，存在并发窗口。旧测试 `B08-ASYNC-03` 仅能“允许死锁牺牲者”并依赖恶意任务 2 次重试收敛（断言 `retryCount ∈ {1,2}`）。**当前状态（§6.1 D4）**：重建事务首条 SQL 对项目行 `SELECT ... FOR UPDATE` 串行化，同项目并发重建不再互相死锁；`B08-ASYNC-03` 收紧为 4 线程×3 轮共 12 次并发直接重建全部成功、0 死锁/异常且 AUTO 并发任务 `retryCount=1`、日志无“准备重试”；`B08-ASYNC-04` 验证持项目行锁期间并发重建阻塞、释放后全部完成且无重复行；`B08-ASYNC-05` 覆盖并发写+重建交错；`B08-ASYNC-02` 收紧为 `retryCount=1`。**剩余限制**：`rebuildProjectStatisticsSummaryAsync` 自身仍无重试（失败仅 ERROR 日志/异常处理器）；恶意任务仍保留 2 次尝试以吸收其他瞬态 DB 冲突（串行化后摘要死锁不再是重试原因）；项目行锁的写入阻塞副作用见 §6.1；无摘要任务状态键与去重；跨实例互斥现由数据库项目行锁提供，但任务状态/去重仍非跨实例一致。
2. **统计汇总重建无独立任务状态/重试/HTTP 手动入口（未修；串行化已做，异步重建失败仍仅日志/无重试）**：Issue #46 已完成同项目串行化（§6.1 D4），但 `rebuildProjectStatisticsSummaryAsync` 失败仍仅记录 ERROR 日志/由 `SimpleAsyncUncaughtExceptionHandler` 记录，不自动重试；THRESHOLD 写路径的摘要重建失败无任务键（`B08-FAIL-01` 断言 `taskStatus` 为 null），只能查日志；恢复依赖后续触发或应用内调用服务方法，无运维 API。建议后续增加任务状态键与受 `super_admin` 保护的手工重建端点，并评估异步重建的事务外重试。
3. **任务去重**：恶意重算无去重/合并，重复触发会各自完整执行，任务状态为最后写入者（`last-writer-wins`）；最终状态收敛但不保证线性化顺序。`B08-ASYNC-03` 验证了 4 次并发触发最终收敛、无重复摘要行。
4. **删除评分**：业务无删除评分接口，删除后的摘要刷新只能由 DB 级删除 + 重算验证（B08-STAT-06）。
5. **异常导出**：当项目无 `is_malicious=1` 记录时 `exportAbnormalScoringRecords` 返回 404（`当前项目暂无被标记为异常的打分记录`），属于既有接口行为，未改。
6. **真实故障恢复**：`@MockBean` 故障测试不执行真实摘要写入，故障解除后真实重建恢复由 `B08-UNIT-20`（任务重试）与 `B08-ASYNC-*`（真实服务重新触发收敛）间接覆盖；未对“摘要重建在真实 DB 上抛出数据库异常后重试恢复”做端到端故障注入。
7. **多实例部署**：Redis 任务状态、缓存失效与异步任务均为单实例观察；多实例下任务状态仍为最后写入者；同项目摘要重建的跨实例互斥由数据库项目行锁保证（Issue #46 D4），但任务去重与任务状态的跨实例一致性仍缺失（同第 3 项）。
8. **`CacheMaintenanceScheduler`**：测试环境 `app.cache.scheduler.enabled=false`，其调度预热/纠偏路径未在本次新增覆盖（既有调度逻辑未改动）。
9. **项目规则变更触发路径**：`ProjectServiceImpl.updateProject` 在规则变化时 afterCommit 触发恶意重算；本次通过恶意任务直接调用与评分写路径覆盖规则执行，未新增 updateProject 端到端用例（`ScoringRecordServiceImpl`/`ProjectServiceImpl` 非本次修复范围）。
10. **统计与导出的“同一快照”**：统计接口读摘要表，导出读原始记录；二者口径一致，但非同一事务快照。若在两次调用之间发生评分写入且摘要尚未刷新，可能出现短暂差异（窗口见 §4.3）。
11. **项目行锁串行化的残余风险（Issue #46 引入/未验证项）**：重建持项目行锁期间，引用 `project` 的子表写入（评分 `scoring_record`、`project_group`、`project_scorer`、`submission_record` 等，外键校验需对父项目行取共享锁）与项目编辑会短暂等待；不同项目仅在项目行锁层面不互斥，摘要表共享索引上的并发/间隙锁未单独实测；大项目或长重建导致 `innodb_lock_wait_timeout` 的风险未验证。既有锁序反转（评分写入先锁 `project_group` 再经外键等父项目行；`updateProject` 先更新 `project` 行再操作 `project_group` 等子表）非本 PR 引入，本 PR 未修复。本次测试仅证明同项目重建串行化后无摘要表 `DELETE`/`INSERT` 死锁与并发写+重建最终收敛，未覆盖上述残余风险。

## 7. 后续建议

- （Issue #46 已完成）同项目摘要重建已通过项目行 `FOR UPDATE` 串行化（§6.1 D4），并发 DELETE/INSERT 摘要表死锁已消除；剩余建议：为 `rebuildProjectStatisticsSummaryAsync` 增加事务外重试，使异步重建失败可恢复而非仅日志。
- 增加统计摘要重建任务状态键与受 `super_admin` 保护的手工重建接口（及任务状态查询），补齐运维可诊断/可恢复闭环。
- 若业务需要评分删除/撤回，补充对应接口、缓存失效与摘要/恶意重算触发，并纳入本矩阵。

## 8. 参考

- 测试：`src/test/java/com/eval/gameeval/statistics/`、`src/test/java/com/eval/gameeval/integration/statistics/`
- 夹具：`src/test/resources/db/statistics-fixtures.sql`、`statistics-fixtures-cleanup.sql`
- 相关文档：`docs/security/rbac-matrix.md`（B05）、`docs/operations/database-migration.md`（B07）、`ARCHITECTURE.md` §4.2/§4.3
