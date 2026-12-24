# 架构决策记录（ADR）

本目录记录 GameEvalSys Backend 重要且难以回退的架构决策，供开发者、运维与 Coding Agent 了解决策背景与约束。

- 新决策：复制 [template.md](./template.md) 为 `NNNN-kebab-case-title.md`，填写后在下方索引登记，并在 PR 中关联 Issue。
- 状态流转：`Proposed → Accepted → Superseded / Deprecated`。**已 Accepted 的 ADR 不直接改写结论**；如需变更，新增 ADR 并在旧 ADR 状态中标注 `Superseded by ADR-NNNN`。
- ADR 只记录“为什么这样决定、约束是什么”，具体操作步骤放 `docs/operations/`，代码结构与模块职责放 `ARCHITECTURE.md`。
- 文档中不得写入真实凭据或生产数据。

## 索引

| 编号 | 标题 | 状态 | 日期 | 关联 | 说明 |
|---|---|---|---|---|---|
| [ADR-0001](./0001-auth-session-and-response-contract.md) | 认证会话模型与统一响应契约 | Accepted（B05 #30 实现补充见修订记录） | 2026-12-23 | #26、#30 | JWT Access Token + Redis 会话 + 每请求 DB 用户/角色校验；Refresh 严格单次轮换并拉黑旧 Access；`ResponseVO` 与 HTTP 状态并存（含 409 `retryable`）；代理信任边界、CORS 预检、日志脱敏；后端授权为唯一依据 |
| [ADR-0002](./0002-schema-authority-and-migrations.md) | 权威 Schema 与版本化迁移机制 | Accepted | 2026-12-23 | #26、#31 | `deploy/shared/mariadb/01-schema.sql`（LXC 副本字节一致）为权威全新安装 Schema；Flyway 11.8.2（V1 baseline + 幂等 V2 旧部署升级，`baseline-on-migrate=true`、`baseline-version=1`）；不执行 `SET GLOBAL`；详见 `docs/operations/database-migration.md` |
| [ADR-0003](./0003-install-schema-increments.md) | 全新安装 Schema 的前向增量校验 | Accepted | 2026-12-24 | AI-B01 | 固定 V1/V2 摘要，安装 SQL 按版本追加并校验 V3+ 原文，隔离 MariaDB 验证三条迁移路径 |

> 说明：ADR-0001、ADR-0002 均已于 2026-12-23 接受并落盘；操作步骤（初始化、升级、失败恢复、账号权限）以 `docs/operations/` 为准。已 Accepted 的结论不直接改写；B05 #30 在 ADR-0001 既定决策框架内做了实现补充（含刷新轮换/撤销、每请求 DB 校验、代理信任边界、错误契约与日志脱敏），已在文末追加「修订记录」，未改变决策方向；后续如改变决策方向须新增 ADR 并在此登记，旧 ADR 标注 `Superseded by ADR-NNNN`。完整接口矩阵与接受风险见 [docs/security/rbac-matrix.md](../security/rbac-matrix.md)。

## 何时需要写 ADR

- 影响多个模块或跨前后端/部署的接口、认证、缓存、事务、异步、数据模型决策；
- 难以回退或回退成本高的选择（Schema、认证令牌语义、部署拓扑、存储选型、依赖引入）；
- 需要明确“不做什么/禁止什么”的约束（例如禁止前端授权、禁止手工改汇总表）；
- 对既定方案的实质性修订或取代。

日常缺陷修复、文案/样式调整、局部实现细节无需 ADR；写入 PR 描述与测试即可。

## 现有 ADR

### ADR-0001 认证会话模型与统一响应契约（Accepted，2026-12-23）

- 文件：[0001-auth-session-and-response-contract.md](./0001-auth-session-and-response-contract.md)
- 摘要：Access Token 使用 JWT（HS256），但**有效性以 Redis 会话 + 每请求 DB `sys_user` 校验为准**（`auth:session:*`、`auth:user:sessions:*`、`auth:refresh:*`、`auth:blacklist:access:*`、`auth:user:tokenVersion:*`；用户存在/启用/未删除，角色以 DB `role` 为准）；Refresh Token 仅 HttpOnly Cookie + `sid` 使用（`refreshToken` 不进入响应体），严格单次轮换、拉黑旧 Access `jti`，重放/不匹配撤销会话；统一响应 `ResponseVO` 与 HTTP 状态（400/401/403/404/409/500）并存，并发冲突 `409 + retryable=true`、未预期/数据访问错误 `500 + retryable=false`；已认证未知路由统一 404 `ResponseVO`，未认证 `/actuator/**` 401，CORS 预检在鉴权前处理；后端授权以收紧后的 `SecurityConfig` + Service 归属校验为准，前端路由仅作 UX；登录 IP 由 `ClientIpResolver` 按 `app.security.trusted-proxies` 信任边界解析。B05（#30）审计详见 [docs/security/rbac-matrix.md](../security/rbac-matrix.md)，修订明细见 ADR-0001 文末。

### ADR-0002 权威 Schema 与版本化迁移机制（Accepted，2026-12-23，B07 / #31）

- 文件：[0002-schema-authority-and-migrations.md](./0002-schema-authority-and-migrations.md)
- 摘要：`deploy/shared/mariadb/01-schema.sql`（20 张业务表 + 种子 + 事件 `update_project_status`）为全新安装唯一权威 schema，`deploy/lxc-multi-ct/ct-mariadb/01-schema.sql` 为字节一致副本，并用 `deploy/shared/mariadb/check-schema-sync.sh` 校验 shared/LXC/V1 一致；引入 Flyway 11.8.2（`flyway-core` + `flyway-mysql`，覆盖 Spring Boot 管理的 9.22.3 以支持 MariaDB 11.4），`V1__baseline_schema.sql` 为基线、`V2__upgrade_from_legacy_deploy_schema.sql` 为旧部署 schema 的幂等增量升级（只新增、不删除/不改写数据）；`baseline-on-migrate=true`、`baseline-version=1`、`validate-on-migrate=true`、`clean-disabled=true`、`enabled=${FLYWAY_ENABLED:true}`。空库执行 V1+V2；`01-schema.sql` 初始化库与旧库启动时 baseline V1 + 幂等 V2；三条路径最终结构一致（B07 已实测）。schema/V1/V2 只创建事件，**不执行 `SET GLOBAL event_scheduler`**，事件调度器由 Docker `--event-scheduler=ON` 或 LXC MariaDB 配置 `event_scheduler=ON` 开启；迁移账号需 `gameeval.*` DDL + `EVENT`（`GRANT ALL` 已满足，无需 SUPER），可按操作文档拆分迁移/运行账号。历史脚本（`src/main/resources/db/sql.sql`、`testSql.sql`、`sqlScheduler*.sql`、`db/devDataTransfer/*.sql`）标为历史/废弃，不再作为新环境初始化依据；禁止直接改生产库或手工修补汇总表。
- 操作与验证：迁移/升级/失败恢复（`flyway repair`、备份恢复）与实测证据见 [database-migration.md](../operations/database-migration.md)；备份/恢复与 Flyway 的交互见 [backup-restore.md](../operations/backup-restore.md)；共享资产说明见 [deploy/shared/mariadb/README.md](../../deploy/shared/mariadb/README.md) 与 [deploy/lxc-multi-ct/ct-mariadb/README.md](../../deploy/lxc-multi-ct/ct-mariadb/README.md)。`check-schema-sync.sh` 已于 2026-12-23 接入 CI（初始化测试库前执行）；其余未验证项（真实 LXC、MySQL 8、多实例并发首次迁移）见 ADR 与操作文档。
