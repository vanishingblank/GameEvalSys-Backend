## 变更摘要

<!-- 用 1-3 句话说明改了什么、为什么改、影响谁。 -->

## 关联 Issue

<!-- 必填：Fixes #xxx / Refs #xxx；没有对应 Issue 时说明原因。 -->

- Fixes #
- Refs #

## 变更类型

- [ ] 功能（feat）
- [ ] 缺陷修复（fix）
- [ ] 文档（docs）
- [ ] 重构（refactor，无行为变化）
- [ ] 测试/构建/CI（test/build/ci）
- [ ] 部署/配置（deploy/config）
- [ ] 数据库 Schema/迁移（schema/migration）
- [ ] 安全/权限（security）

## 影响范围

<!-- 勾选并简述：API/契约、模块、数据、部署、配置项、权限、缓存、异步任务。 -->

- 影响模块/文件：
- API/响应契约变化：无 / 有（说明兼容性）：
- 配置/环境变量变化：无 / 有（列出变量与默认值，不含真实凭据）：
- 数据库 Schema/数据变化：无 / 有（见下节）：
- 权限/会话/缓存/异步行为变化：无 / 有（说明）：

## 测试结果（必填，附实际命令与输出）

> 不得只写“测试通过”；请粘贴关键输出（Tests run / BUILD SUCCESS / 失败项与原因）。未运行的检查请注明原因。

- 环境（隔离环境说明；**不得连接生产/真实数据**）：
- 命令与结果（当前全量基线 `clean verify` 189 tests；覆盖率门禁 30% 行覆盖，2026-12-23 实测行覆盖约 60%、指令覆盖约 35%）：

```text
# 示例：
# ./scripts/run-backend-tests.sh clean verify
# Tests run: 189, Failures: 0, Errors: 0, Skipped: 0
# All coverage checks have been met.
# BUILD SUCCESS
```

- 新增/修改的测试及覆盖场景（事务回滚、并发、权限矩阵、缓存一致性等）：
- 未运行/未覆盖项及原因：
- 手工验证（如适用，步骤与结果）：

## 数据库 / Schema 变更

- [ ] 无数据库变更
- [ ] 有变更（必须说明以下内容）：
  - 权威 Schema / 迁移脚本：`deploy/shared/mariadb/01-schema.sql`、Flyway `V*__*.sql` 或等价迁移（遵循 B07 #31 机制，**不得直接改生产库**）
  - 旧数据兼容/回填步骤：
  - 升级演练结果（旧版 schema 副本 → 新 schema，含重复执行/失败恢复）：
  - 回滚方式与备份要求（参考 `docs/operations/backup-restore.md`）：
  - 历史脚本（`sql.sql`/`testSql.sql`/`sqlScheduler*.sql`/`devDataTransfer`）是否受影响：

## 部署 / 配置变更

- [ ] 无部署/配置变更
- [ ] 有变更：
  - 更新文件（`deploy/README.md`、`deploy/docker-single/**`、`deploy/lxc-multi-ct/**`、`.env.example` 等）：
  - 新环境变量/端口/健康检查/启动顺序变化：
  - 是否已在隔离环境验证 Compose/配置（命令与结果）：

## 风险与回滚（必填）

- **风险**：本次变更可能造成的影响（兼容性、数据、性能、安全、部署失败等）。
- **回滚方案**：代码回滚步骤（镜像/分支/配置）；如涉及数据/Schema，说明是否需要恢复备份、**数据丢失窗口**、Redis 缓存/会话清理步骤；如不适用请写“代码回滚即可，无数据影响”。
- **验证回滚是否可行**：

## 文档同步

- [ ] `AGENTS.md`（规范/命令/约束变化）
- [ ] `ARCHITECTURE.md`（模块/依赖/请求流/认证/缓存/事务/部署变化）
- [ ] `README.md`（快速开始/鉴权/部署/测试命令）
- [ ] `deploy/README.md`、`deploy/docker-single/README.md`、`deploy/lxc-multi-ct/README.md`、`deploy/shared/README.md`
- [ ] `docs/operations/`（备份/恢复/迁移/升级/发布手册）
- [ ] `docs/security/rbac-matrix.md`（权限/角色/会话撤销/Cookie/CORS/代理信任/日志脱敏/错误契约变化；同步接口矩阵、接受风险与测试）
- [ ] `docs/adr/`（重要架构决策新增 ADR 并在 `docs/adr/README.md` 登记；认证/会话/响应契约变化同步 ADR-0001）
- [ ] 不适用（说明原因）：

## 安全与数据检查

- [ ] 未提交 `.env`、真实凭据/密钥、Token/Cookie、生产数据、真实用户数据或数据库备份文件
- [ ] 日志/响应/注释中未泄露敏感信息；`@LogRecord` 未用于含敏感入参/出参的方法
- [ ] 新增/修改接口有认证与授权/归属校验；未把前端权限当作后端授权依据；调整 `SecurityConfig` 已补四角色矩阵测试并同步 `docs/security/rbac-matrix.md`
- [ ] 响应/错误契约符合 `ResponseVO`/HTTP 状态约定（含并发冲突 `409 + retryable`、500 `retryable=false`）；事务内未吞异常；`afterCommit`/缓存失效正确
- [ ] 敏感字段（密码/Token/Cookie/密钥）未进入日志或响应；新增 `@LogRecord` 已评估脱敏（`SensitiveDataMasker`）；代理头信任遵循 `APP_SECURITY_TRUSTED_PROXIES`，CORS 来源非 `*`
- [ ] 涉及 SQL 的改动使用参数绑定/注解 SQL（无拼接注入）；分页/批量操作有边界限制
- [ ] 未连接/修改生产环境或共享数据；演练/测试使用隔离环境与合成数据

## 提交前检查清单

- [ ] 改动仅包含本任务/本 Issue 范围，无无关格式化或顺手重构
- [ ] 已自审 `git diff`；无 `target/`、临时文件（如 `.drill-tmp/`）、备份文件、误提交的密钥
- [ ] 相关单元/集成测试已运行并通过；新增/修复逻辑有测试覆盖
- [ ] 未降低既有功能/API 兼容性；如有意变更已在“影响范围/风险”说明
- [ ] 事务/缓存/异步/权限/部署文档已按上表同步
- [ ] 已确认未执行 `git push --force`/改写共享历史等破坏性 Git 操作
