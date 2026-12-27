# GameEvalSys Backend

项目评分平台后端服务，提供认证与会话、用户、项目管理、评审分组、打分标准、评分记录、作业提交、统计导出、动态路由与运维监控等 API。

前端仓库：<https://github.com/AleFlyX/GameEvalSys-Frontend>（独立仓库；后端 API 默认以根路径暴露，前端/反向代理通过 `/api/v1` 前缀转发，开发环境由 Vite 代理去掉前缀）。

> 文档导航：系统架构见 [ARCHITECTURE.md](./ARCHITECTURE.md)；工程规范与 Agent 约束见 [AGENTS.md](./AGENTS.md)；RBAC 权限矩阵与会话安全审计见 [docs/security/rbac-matrix.md](./docs/security/rbac-matrix.md)；部署见 [deploy/README.md](./deploy/README.md)；备份/恢复与演练见 [docs/operations/backup-restore.md](./docs/operations/backup-restore.md)；架构决策见 [docs/adr/README.md](./docs/adr/README.md)；依赖审计见 [docs/dependencies/dependency-audit-2026-12-23.md](./docs/dependencies/dependency-audit-2026-12-23.md)。

## AI 评分辅助

支持 DeepSeek 和明确授权的兼容网关。评分标准、作业评分、统计报告与互评复核共用模型，各自配置开关、每日预算、输出上限和超时。升级至 V9 后保留已保存的旧值。超级管理员可在「AI 配置」点「填入推荐值」，核对后保存。详见 [DeepSeek 接入与升级](deploy/README.md#deepseek-接入与升级)。

管理员可在新建标准时异步生成、预览并调整草稿。功能默认关闭，只有手动确认才保存标准。原有标准支持可选分档，不提供整份生成。详见 [接口](docs/api/README.md)、[配置与限额](deploy/README.md) 和 [权限](docs/security/rbac-matrix.md)。

管理员可按项目异步生成统计报告，浏览历史并导出已完成报告的 DOCX 或 PDF。报告默认关闭，使用生成时冻结的统计快照。超级管理员可在超管后台「AI 配置」（`/super-admin/ai-settings`）查看/调整模型地址、模型名、API Key、功能开关、每日预算、限流与后台任务参数；保存后写入 `ai_settings` 并实时生效（工作线程数需重启完全生效，多实例约 5 秒内同步），API Key 加密保存且永不回显。配置、数据范围和停用流程见 [AI 部署说明](deploy/README.md#ai-评分辅助)。

开启 `enable_ai_scoring` 后，后端在作业提交事务完成后登记后台任务，按项目标准生成逐指标参考分。教师或评审可在「作业评分」列表查看 AI 摘要，打开详情按分类审阅指标、评分依据和材料覆盖情况。附件下载与 AI 共用读取层。默认只读本地目录，也支持[私有 S3 桶和 RustFS](deploy/rustfs/README.md)。关闭 AI 后下载仍需访问对应存储。教师采纳、调整并确认后，学生才能看到最终成绩。

项目文件始终必交。教师可在项目的「作业配置」中将答辩材料设为必交（默认）、选交或不收取。选交时只交项目文件即可。重交会替换整份作业，未附答辩材料会清除旧附件引用。

Word、Excel、源码和说明请放在项目 ZIP 内，答辩材料支持 PPT、PPTX 和 PDF。后台先在本地筛选文件，按指标检索节选，将项目资料、评分标准、提交说明和材料节选交给模型。服务端不会主动附加学生账号和上传路径，正文中的身份信息仍需提交前核对。RAR、7z 和扫描件 OCR 暂不支持。功能默认关闭，启用前请确认[格式、读取限额与升级步骤](deploy/README.md#作业-ai-评分参考)。

## 技术栈

- Java 17、Spring Boot 3.2.12（G04-B 批 1a；3.2 线最后补丁，仍 EOL）、Maven Wrapper（`./mvnw`）
- Spring Security：JWT Access Token（Bearer）+ Redis 会话/刷新令牌/黑名单 + Refresh Cookie，`STATELESS`
- MyBatis 3.0.3 / MyBatis-Plus 3.5.5（Mapper 全部为注解 SQL，无 XML）
- MariaDB 11.4（`mariadb-java-client`，HikariCP；保留 `mysql-connector-j` 兼容依赖）；Schema 与 Flyway 迁移使用 MariaDB 语法（未在 MySQL 8 验证）
- Redis 7（Lettuce，RESP2）：会话、缓存、在线用户索引、路由缓存
- JWT（jjwt 0.11.5，HMAC-SHA256）、BCrypt
- Apache POI 4.1.2（含 `poi-scratchpad`，Excel 导出与旧版 Office 材料提取）、PDFBox 3.0.8（报告导出与 PDF 材料提取）、Hutool 5.8.22、ip2region 3.3.7（v4 + v6 离线库）
- Lombok 1.18.36、Jackson 2.18.13（覆盖 Boot 托管版本）；Tomcat 10.1.63、MariaDB Connector/J 3.3.7、Netty 4.1.137.Final（G04-B 批 1a 覆盖，见 [docs/dependencies/dependency-audit-2026-12-23.md](./docs/dependencies/dependency-audit-2026-12-23.md)）
- 测试：JUnit 5 / Spring Boot Test；JaCoCo 0.8.11（`verify` 阶段行覆盖门禁 30%；2026-12-23 最终 `clean verify`（280 tests）实测行覆盖 66.0%（4,830/7,316）、指令覆盖 68.5%（21,646/31,623）、分支 50.8%、方法 82.0%；B01 基线行覆盖约 13% 时曾临时降至 10%，B02–B05 后恢复 30%；Lombok 1.18.36 生成方法带 `@lombok.Generated` 被 JaCoCo 过滤，统计口径为手写代码）

## 核心能力

| 领域 | 接口前缀 | 说明 |
|---|---|---|
| 认证与会话 | `/auth` | `POST /auth/login`、`POST /auth/refresh`、`POST /auth/logout`、`GET /auth/me`、`GET /auth/routes`、`GET /auth/sessions/me` |
| 用户管理 | `/users` | 创建/编辑/批量启停/改密/删除/列表/概览/批量查询 |
| 项目管理 | `/projects` | 创建/更新/结束/列表/概览/详情/授权项目/项目小组/项目评分记录/学生互评名单 |
| 小组与评审组 | `/groups`、`/reviewer-groups` | 小组与评审组 CRUD、成员/项目关联、概览 |
| 打分标准 | `/scoring-standards` | 标准、指标分类、指标；列表/详情/概览 |
| 打分记录与总览 | `/scoring/records`、`/scoring/overview` | 提交/修改评分、查询记录与个人总览 |
| 统计与导出 | `/projects/{projectId}/statistics`、`/projects/{projectId}/export`、`/statistics/platform` | 项目/平台统计、异常分数、Excel 导出 |
| 作业提交 | `/submissions` | 我的提交项目/提交记录/历史/成绩、创建/覆盖提交、BFF 上传回调；教师评分列表/详情、AI 参考分、草稿、确认最终分与打回 |
| 管理端会话 | `/admin/sessions`、`/admin/online-users` | 会话查询、在线用户、踢单会话/踢用户全部会话（仅 admin/super_admin） |
| 菜单与动态路由 | `/admin/menus`、`/auth/routes` | 菜单 CRUD、按角色下发路由树（路由缓存按角色+版本隔离） |
| 服务监控 | `/admin/monitor` | 健康/总览/JVM/OS/数据源/Redis/配置/最近告警日志/SSE 流（仅 super_admin） |

详细职责、依赖关系与请求流见 [ARCHITECTURE.md](./ARCHITECTURE.md)。

## 项目结构

```text
.
├─ src/main/java/com/eval/gameeval
│  ├─ controller      # REST API（14 个控制器）
│  ├─ service         # 业务接口 + impl/（11 接口、13 实现）
│  ├─ mapper          # 注解 SQL Mapper（15 个）
│  ├─ models          # DTO / VO / entity / enums
│  ├─ security        # JWT、Redis 会话存储、当前用户、上传回执校验
│  ├─ config          # Security、CORS、Redis 配置
│  ├─ interceptor     # Token 认证过滤器、401/403/404 处理器
│  ├─ aspect          # @LogRecord 操作日志切面
│  ├─ exception       # GlobalExceptionHandler（校验/绑定/解析错误）
│  ├─ init            # 初始管理员、汇总回填、缓存预热与状态纠偏调度
│  ├─ logging         # 最近 WARN+ 日志环形缓冲（监控接口读取）
│  └─ util            # Redis Key/缓存/Token/IP 归属地工具
├─ src/main/resources # application.yml、logback-spring.xml、db/（历史脚本、迁移、夹具）、ip2region/
├─ src/test           # 单元测试 + integration/（隔离 MariaDB + Redis）；application-test.yml、夹具
├─ deploy             # 单机 Docker / LXC 多 CT / 共享初始化资产 / 隔离测试依赖
├─ scripts            # run-backend-tests.sh（容器化隔离测试）
├─ docs               # operations/（备份恢复/迁移）、adr/、历史设计/测试/监控文档
├─ .github            # CI（workflows/ci.yml）与 PR 模板
├─ ARCHITECTURE.md / AGENTS.md / README.md
└─ pom.xml / mvnw / .mvn
```

## 快速开始（本地开发）

### 1. 环境要求

- JDK 17+、Maven 3.9+（或使用仓库自带 `./mvnw`；本机无 JDK 时可用容器化 Maven，见「本地开发/测试」）
- MariaDB 11.4（本地开发默认连接 `127.0.0.1:3306/gameeval`，可用环境变量覆盖；部署/迁移基线为 MariaDB 11.4，安装 Schema 与 Flyway 迁移使用 MariaDB 语法，未在 MySQL 8 验证）
- Redis 7+（本地开发默认连接 `127.0.0.1:6379`，DB 0，可用环境变量覆盖）
- 如需使用上传回调/提交功能：与 upload-bff 对齐 `FILE_RECEIPT_*` 配置（见 [deploy/README.md](./deploy/README.md)）

### 2. 初始化数据库

应用启动时由 **Flyway** 管理 Schema（默认启用：`spring.flyway.enabled=${FLYWAY_ENABLED:true}`、`baseline-on-migrate=true`、`baseline-version=1`、`clean-disabled=true`；迁移脚本在 `src/main/resources/db/migration/`）。权威全新安装 Schema 为 [deploy/shared/mariadb/01-schema.sql](./deploy/shared/mariadb/01-schema.sql)（28 张业务表、菜单/角色菜单种子及 `update_project_status` 事件）。安装文件依次包含建库头部、V1 原文与 V3+ 安装片段。V3 新增 AI 运行审计与预算三张表，V4 新增可空评分分档 JSON，V5 新增统计报告表与运行租约字段，V6 新增互评名单与成员两表，V7 新增 `ai_submission_grade`（作业 AI 评分任务）、`submission_score` 的 AI 置信度/依据字段及「提交作业」「作业评分」菜单，V8 新增 `ai_settings`（超级管理员界面的 AI 运行配置单行与 `super-ai-settings`「AI 配置」菜单，API Key 加密保存）。V9 为四项 AI 业务分别配置输出和超时，并增加草稿、作业的输入上限。V10 增加答辩材料提交方式，并允许答辩附件为空。

本地开发二选一：

```bash
# 方式 A（推荐，最简）创建空库（utf8mb4），启动应用时 Flyway 自动执行 V1 及后续迁移
mariadb -uroot -p -e "CREATE DATABASE IF NOT EXISTS gameeval CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
./mvnw spring-boot:run    # 启动时 Flyway 自动迁移；应用账号需具备 DDL/EVENT 权限（本地 root 满足）

# 方式 B 先导入权威 schema，再启动应用（Flyway 记录基线 V1 并执行 V2 及后续迁移）
mariadb -uroot -p < deploy/shared/mariadb/01-schema.sql
./mvnw spring-boot:run
```

- 脚本内含 `CREATE DATABASE IF NOT EXISTS gameeval` 与 `USE gameeval;`；如使用自定义库名，请改写库名后导入（参考 `deploy/test/init-test-db.sh`）。
- 初始化/启动完成后确认：事件已创建且调度器已开启：`SHOW EVENTS FROM gameeval; SELECT @@event_scheduler;`；Flyway 历史表应包含 V1（空库为 SQL，预装库为 BASELINE）以及 V2–V10 的成功记录，库内共 **29** 张表（28 张业务表及 `flyway_schema_history`）。MariaDB 需在服务配置中设置 `event_scheduler=ON`（`SET GLOBAL` 仅临时生效、重启即失效；Docker 单机通过 `--event-scheduler=ON`，LXC 见部署 README；权威 schema/V1/V2 不执行 `SET GLOBAL`）。
- Schema 同步自检：`./deploy/shared/mariadb/check-schema-sync.sh`（校验 shared 与 LXC 副本、V1/V2 摘要和 V3+ 安装片段）；B07 交付说明见 `deploy/shared/mariadb/README.md`、`deploy/lxc-multi-ct/ct-mariadb/README.md`。
- **Schema 变更与既有库升级**：遵循 B07（#31）的版本化迁移机制（新增 `V{N}__*.sql`，同步权威 schema 与测试夹具；既有旧版库从 V2 起按顺序应用待执行的迁移），不要直接改生产库或手工修补汇总表；`FLYWAY_ENABLED=false` 仅用于排障/特殊迁移，正常发布不要关闭。详见 [docs/operations/database-migration.md](./docs/operations/database-migration.md) 与 [docs/adr/0002-schema-authority-and-migrations.md](./docs/adr/0002-schema-authority-and-migrations.md)。
- `src/main/resources/db/sql.sql`、`testSql.sql`、`sqlScheduler*.sql`、`db/devDataTransfer/*.sql` 已标为历史/废弃，**不再作为新环境初始化依据**（见 `src/main/resources/db/README.md`）。

### 3. 配置应用

开发默认配置在 `src/main/resources/application.yml`，**当前配置不包含真实凭据**；所有敏感项与连接信息通过环境变量覆盖（默认值仅用于本地开发）。公开历史提交/旧版文档中出现过的凭据已脱敏，但**旧口令必须由仓库所有者/运维在对应环境轮换**，文档脱敏不等于轮换完成（见 [backup-restore.md](./docs/operations/backup-restore.md) §7）：

| 环境变量 | 默认值（本地） | 说明 |
|---|---|---|
| `SPRING_DATASOURCE_URL` | `jdbc:mariadb://127.0.0.1:3306/gameeval?...` | 数据库连接串 |
| `SPRING_DATASOURCE_USERNAME` / `SPRING_DATASOURCE_PASSWORD` | `root` / 空 | 本地开发账号；生产使用最小权限应用账号 |
| `SPRING_DATA_REDIS_HOST` / `PORT` / `PASSWORD` / `DATABASE` | `127.0.0.1` / `6379` / 空 / `0` | Redis 连接 |
| `FLYWAY_ENABLED` | `true` | Flyway 启动迁移开关；仅排障/特殊迁移设为 `false`（关闭后不会自动升级 Schema） |
| `JWT_SECRET` / `JWT_ISSUER` | 占位值 / `gameeval` | 生产必须替换为 ≥32 字节强随机密钥 |
| `APP_ADMIN_INIT_ENABLED`、`APP_ADMIN_INIT_USERNAME`、`APP_ADMIN_INIT_PASSWORD_HASH`（或 `APP_ADMIN_INIT_PASSWORD`） | `true` / 空 / 空 | 仅当 `sys_user` 为空时创建初始管理员；推荐 BCrypt 哈希；生产初始化后关闭 |
| `APP_CORS_ALLOWED_ORIGINS` | `CorsConfig` 内置本地来源 | 允许的前端来源（逗号分隔）；生产禁止 `*`（`*` 会反射任意来源 + 凭据） |
| `APP_SECURITY_TRUSTED_PROXIES` | `127.0.0.0/8,::1/128,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16` | 可信代理 IP/CIDR（回环+私网，适配 Docker/LXC nginx）；仅直连对端属于可信代理时才读取 `X-Forwarded-For`/`X-Real-IP`；若后端可被不可信内网直达，请收窄为仅反代地址。两个 compose 与 `.env.example` 已透传 |
| `AUTH_REFRESH_COOKIE_*` | 见 `application.yml` | Refresh Cookie 名称/路径/HttpOnly/Secure/SameSite/Max-Age；默认 `Path=/api/v1/auth/refresh` |
| `FILE_RECEIPT_SECRET` / `FILE_RECEIPT_ISSUER` / `FILE_RECEIPT_AUDIENCE` | 占位值 / `upload-bff` / `game-evaluate-backend` | 上传回执校验；`FILE_RECEIPT_SECRET` 必须 ≥32 字符，生产必须替换并与 upload-bff 对齐 |
| `IP2REGION_XDB_PATHS` | 内置 v4+v6 classpath 资源 | IP 离线库路径（`classpath:` 或 `file:`） |

- 部署 profile 使用 `deploy/docker-single/backend/application-docker.yml`（`SPRING_PROFILES_ACTIVE=docker`）与 `deploy/lxc-multi-ct/ct-backend/application-lxc.yml`（`lxc`），由 `/app/config/` 挂载加载；部署变量见各目录 `.env.example` 与 README，**不要把真实凭据写入仓库或 `.env.example`**。
- 应用只会在 `sys_user` 为空且提供了用户名与有效口令（`APP_ADMIN_INIT_PASSWORD_HASH` 为 `$2a$/$2b$/$2y$` 开头，或提供 `APP_ADMIN_INIT_PASSWORD`）时创建初始管理员；已有用户不会重置任何账号。

### 4. 启动服务

```bash
# 本地开发（JDK 17 + Maven；默认监听 8080）
./mvnw spring-boot:run

# 构建 jar（跳过测试）
./mvnw -B clean package -DskipTests
```

默认端口：`8080`。启动后可使用初始管理员登录，或参考下方「鉴权说明」；如需容器化/部署形态，见「部署说明」。

## 本地开发/测试（B01 已实测）

> 以下命令于 2026-12-23 在隔离环境实测：**最终 `clean verify` = 280 tests / 0 failures / 0 errors / 0 skipped、`All coverage checks have been met`、`BUILD SUCCESS`**（演进：B01 基线 57 → B02–B05 189 → Wave 3 280；其中 G06-B 39、F07-B 6、B08 46）。JaCoCo 行覆盖门禁 **30%**；最终报告（85 个被分析类；Lombok `@Generated` 生成方法由 JaCoCo 过滤）实测 **行覆盖 66.0%（4,830/7,316）、指令覆盖 68.5%（21,646/31,623）、分支 50.8%、方法 82.0%**（B01 基线行覆盖约 13% 时曾临时降至 10%；以 `pom.xml` 与 JaCoCo 报告为准）。**新装路径**已复验：以权威 schema 重置 `gameeval_test`（21 张表）→ Flyway 记录基线 V1（`baselined schema with version: 1`）并执行 V2（`applied 1 migration ... now at version v2`）→ 全量测试通过、coverage checks met、`BUILD SUCCESS`；后续启动上下文显示 `up to date`（该复验在 189 tests 时执行；Wave 3 后测试在同一新装路径库上全量通过）。测试只允许连接隔离库/Redis，**不得指向生产或真实数据**。

### 1. 一键容器化测试（推荐；只需 Docker）

自动启动隔离 MariaDB 11.4 + Redis 7（定义在 `deploy/test/docker-compose.yml`，默认 `127.0.0.1:13306` / `127.0.0.1:16380`），用权威 schema 初始化 `gameeval_test`，再用容器化 Maven（`maven:3.9-eclipse-temurin-17`）运行测试；**无需本机 JDK/Maven**：

```bash
# 完整构建 + 单元/集成测试 + JaCoCo 行覆盖门禁（30%）
./scripts/run-backend-tests.sh clean verify

# 仅跑指定测试
./scripts/run-backend-tests.sh test -Dtest=ScoringStandardIntegrationTest
```

- 隔离测试环境：`deploy/test/docker-compose.yml`（MariaDB 11.4 + Redis 7）；测试库 `gameeval_test` 由 `deploy/test/init-test-db.sh` 用权威 schema 初始化；应用启动时 Flyway 记录基线 V1 并执行 V2 及后续迁移；测试期间 `APP_ADMIN_INIT_ENABLED=false`、`APP_CACHE_SCHEDULER_ENABLED=false`、Redis 使用 DB 1。仅在排障时临时用 `FLYWAY_ENABLED=false`。
- 端口被占用时可用 `MARIADB_TEST_PORT`、`REDIS_TEST_PORT` 覆盖；如需改库名/密码可用 `TEST_DB_NAME`、`MARIADB_ROOT_PASSWORD`、`REDIS_TEST_PASSWORD`（仅限隔离环境）；镜像可用 `MAVEN_IMAGE` 覆盖。
- **修改 schema 后**：先 `docker compose -f deploy/test/docker-compose.yml down`（仅移除测试容器与测试数据，不会影响其他环境），再重跑；否则已有测试库不会重新初始化。
- 若本机已有其他容器占用 `13306`/`16380`（例如手工启动的 `gameeval-test-mariadb`），`docker compose up` 会因端口冲突失败；请先停止占用容器，或用 `MARIADB_TEST_PORT`/`REDIS_TEST_PORT` 指向空闲端口（脚本按这些变量启动并连接）。
- 测试容器/测试库可随时销毁重建，不含真实数据；不要将 `deploy/test` 用于生产。

### 2. 本机 JDK 17 + Maven 3.9+ 运行（已有本地隔离 MariaDB/Redis）

1. 初始化测试库：使用 `deploy/test/init-test-db.sh`，或手工创建 `gameeval_test` 并导入 `deploy/shared/mariadb/01-schema.sql`（把库名改写为 `gameeval_test`）。
2. 设置环境变量（示例值仅为本地隔离占位；不要使用共享/生产库）：

```bash
export SPRING_DATASOURCE_URL='jdbc:mariadb://127.0.0.1:13306/gameeval_test?useUnicode=true&characterEncoding=utf8&allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Shanghai'
export SPRING_DATASOURCE_USERNAME='root'
export SPRING_DATASOURCE_PASSWORD='<local-isolated-db-password>'
export SPRING_DATA_REDIS_HOST='127.0.0.1'
export SPRING_DATA_REDIS_PORT='16380'
export SPRING_DATA_REDIS_PASSWORD='<local-isolated-redis-password>'
export SPRING_DATA_REDIS_DATABASE='1'
export APP_ADMIN_INIT_ENABLED='false'
export APP_CACHE_SCHEDULER_ENABLED='false'

./mvnw -B clean verify
```

- 要求 JDK 17；`./mvnw` 需要仓库内 `.mvn/wrapper/maven-wrapper.properties`（已补齐，Maven 3.9.16）与本机 `unzip`（Windows/CI 通常自带；缺少 `unzip` 的 Linux 环境会回退 `tar.gz` 导致校验失败，建议直接用方案 1 的容器化测试）。
- 测试 profile 为 `src/test/resources/application-test.yml`；不要修改为硬编码远程/生产库。

### 3. 测试夹具与隔离约定

- 夹具：`src/test/resources/db/test-fixtures.sql` 提供固定用户 ID：`1=super_admin`、`2=admin`、`3=scorer`、`4=normal`，测试口令统一为 `test123456`（**仅限隔离测试环境**，不得用于任何真实环境）；由 `BaseIntegrationTest` 在每个测试前于事务内注入并回滚，`INSERT IGNORE` 保证幂等。
- 测试分单元测试（`src/test/java/com/eval/gameeval/service|util|security/`）与集成测试（`src/test/java/com/eval/gameeval/integration/`，依赖真实隔离 MariaDB + Redis）。
- 禁止把测试环境变量指向生产/共享库；禁止用真实用户数据/凭据做样本；测试完成后不得留下无法清理的数据。
- 新增/修复逻辑应配套测试（事务回滚、并发幂等、权限矩阵、缓存一致性等）；不得通过删除断言/跳过测试“变绿”。

### 4. CI

[`.github/workflows/ci.yml`](./.github/workflows/ci.yml)：JDK 17 + MariaDB 11.4 + Redis 7 service containers；先运行 `./deploy/shared/mariadb/check-schema-sync.sh` 校验安装副本、V1/V2 摘要与 V3+ 安装片段，再由 `deploy/test/init-test-db.sh` 初始化 `gameeval_test`，然后执行 `./mvnw -B -ntp clean verify`，并上传 surefire/JaCoCo 报告。测试脚本与 CI 配置的改动需附实测证据。

## 鉴权说明

> 完整接口×角色矩阵、状态码表、已修复项（F1–F14）、接受风险（§10）与未验证项（§11）见 [docs/security/rbac-matrix.md](./docs/security/rbac-matrix.md)（B05 #30）；会话/令牌设计见 [ARCHITECTURE.md](./ARCHITECTURE.md) §5 与 [ADR-0001](./docs/adr/0001-auth-session-and-response-contract.md)。

- 登录：`POST /auth/login`，请求体 `{ "username": "...", "password": "..." }`（示例密码用占位符；请使用你部署时设置的初始管理员口令）；成功返回 Access Token、`sid` 等，并通过 `Set-Cookie` 写入 Refresh Cookie（HttpOnly；`refreshToken` 字段 `@JsonIgnore`，不入响应体）。登录失败统一返回 HTTP 200 + `code=401`“用户名或密码错误”，不写 Cookie。
- Access Token 通过请求头传递：`Authorization: Bearer <token>`；默认有效期 4 小时（`jwt.access-seconds=14400`），Refresh 周期默认 7 天。Access Token 为 JWT，但**有效性以 Redis 会话 + 每请求 DB 用户校验为准**：会话存在、`tokenVersion` 一致、`jti` 未拉黑，且 `sys_user` 存在/启用/未删除；角色以 DB `role` 为准（不信任 JWT 旧角色）。因此 DB 停用/删除/改角色或删除会话/拉黑即即时失效。
- 刷新：`POST /auth/refresh`，请求体 `{ "sid": "<sid>" }` 且浏览器携带 Refresh Cookie（默认路径 `/api/v1/auth/refresh`，与反向代理前缀配套）；**每次刷新轮换 Refresh Token 并拉黑旧 Access `jti`**。旧 refresh 重放/不匹配、DB 用户失效或会话 `tokenVersion` 不一致会撤销该会话并清理在线索引（严格单次轮换、无宽限期：多标签并发刷新需前端串行化，如 `refreshPromise`，否则可能触发重登）。刷新/登出失败会清除 Refresh Cookie。
- 登出：`POST /auth/logout`，需携带 `Authorization: Bearer <token>`，清除 Refresh Cookie 并在 Redis 删除会话/refresh、拉黑当前 `jti`、重建在线索引。
- 安全规则（`SecurityConfig`，按匹配顺序；未列出的路径默认 `authenticated()`）：
  - 放行：`POST /auth/login`、`POST /auth/logout`（仍需 Authorization 头）、`POST /auth/refresh`（需 `sid` + Cookie）。
  - 仅 `ROLE_super_admin`：`/actuator/**`、`/admin/monitor/**`（含 SSE `/admin/monitor/stream`，仅该精确路径允许 `?accessToken=<token>` 回退，带 Authorization 头时优先头）、`/admin/menus/**`、OpenAPI 文档路径 `/v3/api-docs`、`/v3/api-docs/**`、`/v3/api-docs.yaml`、`/swagger-ui.html`、`/swagger-ui/**`（`OPENAPI_ENABLED=false` 时全部 404）。
  - `ROLE_admin` 或 `ROLE_super_admin`：`/admin/sessions/**`、`/admin/online-users/**`、`/admin/users/**`、`/admin/**`、`/users/**`（`PUT /users/me/password` 例外，所有已认证角色可改自己密码）、`/groups/**`、`/reviewer-groups/**`、`/statistics/**`、`GET /projects`、`GET /projects/overview`、`POST /projects`、`PUT /projects/**`、`POST /projects/*/end`、`/projects/*/statistics/**`、`/projects/*/export/**`、`GET /scoring-standards/overview`、`POST /scoring-standards`、`PUT /scoring-standards/**`。
  - 其他接口：`authenticated()`（含 `GET /projects/{id}`、`/projects/{id}/groups`、`/projects/{id}/records`、`/projects/authorized`、`GET /scoring-standards/**`、`/scoring/**`、`/submissions/**`、`/auth/me`、`/auth/routes`、`/auth/sessions/me`）。
- 学生互评为项目可选项。管理员在首份评分前通过 `/projects/{id}/peer-roster` 显式保存完整名单。评审团仍用于选人，普通项目评分人和指定的「仅评审」成员可评全部组，互评成员只能评价其他作品组。详见 [权限矩阵](docs/security/rbac-matrix.md)。
- 角色：`super_admin`、`admin`、`scorer`、`normal`。后端授权以 Spring Security 路径规则 + Service 归属校验为准：`GET /projects/{id}` 要求管理员或已分配 `project_scorer`（非管理员对不存在项目同为 403）；评分用户须为项目 `project_scorer` 且只能操作自己的评分记录；提交/成绩/历史/回调仅限本人提交（跨用户 404）；`admin` 不可创建/修改/设为/删除 `super_admin`、不可删除其他 admin、不可踢 `super_admin` 会话（业务 403）。前端 `/auth/me` 的 `permissions` 与 `/auth/routes` 路由树仅用于展示与导航，**不能替代后端授权**。
- CORS/代理边界：`SecurityConfig` 已启用 CORS（复用 `CorsConfig`，`APP_CORS_ALLOWED_ORIGINS`）；预检在鉴权前处理（允许来源 200/不允许 403）；`*` 会退化为反射任意来源 + 凭据，生产禁止。登录 IP 由 `ClientIpResolver` 解析，仅当直连对端属于 `APP_SECURITY_TRUSTED_PROXIES`（默认回环+私网）时才读取 `X-Forwarded-For`/`X-Real-IP`；若后端可被不可信内网直达，应收窄该值。
- 响应约定：成功/业务错误通常为 HTTP 200 + `ResponseVO{code,message,data}`（`code` 200/400/401/403/404/409/500）；评分并发冲突为 HTTP 200 + `code=409` + `retryable=true`（可安全重试同一幂等请求）；未预期/数据访问错误为 HTTP 500 + `code=500` + `retryable=false`；参数校验错误为 HTTP 400 + `ErrorDetailVO`；安全层未认证/无权限为 HTTP 401/403（未认证访问 `/actuator/**` 返回 401）；未知路由：未认证 404、已认证 404（`NotFoundExceptionAdvice` 统一 `ResponseVO`）。调用方需同时判断 HTTP 状态与 `code`。
- 日志脱敏：登录/刷新/登出已移除 `@LogRecord`；其余 `@LogRecord` 参数/返回值经 `SensitiveDataMasker` 脱敏（密码/Token/Cookie/Authorization/secret 等，含嵌套/集合/`ResponseEntity` 头）。
- 请求追踪：所有响应回写 `X-Request-Id`（合法 `[A-Za-z0-9._-]{8,64}` 原样沿用，缺失/非法生成 UUID）；CORS 通过 `Access-Control-Expose-Headers` 暴露该头；日志 pattern 含 `[%X{requestId:-}]`，失败请求按响应头 ID 在 `docker compose logs backend | grep -F '[<id>]'` 中检索；未改动响应体结构。详见 [docs/operations/observability.md](./docs/operations/observability.md)。
- 会话/缓存存于 Redis：Redis 丢失或清空后所有用户需重新登录，业务数据不受影响；备份/恢复与 Redis 清理见 [docs/operations/backup-restore.md](./docs/operations/backup-restore.md)。

### 已知问题、接受风险与未验证项（未修复）

> 完整清单与理由见 [docs/security/rbac-matrix.md](./docs/security/rbac-matrix.md) §10–§11；下列事项**不得视为已修复**：

- `endProject` 只更新项目 `status='ended'`、不更新 `end_date`，随后 `reconcileProjectStatuses`/事件按未来 `end_date` 可能回写为 `ongoing`（既有逻辑问题，需另开 Issue）。
- **统计摘要并发重建（Issue #46 部分修复）**：同一项目并发重建已通过项目行 `SELECT ... FOR UPDATE` 串行化，并发 DELETE+INSERT 摘要表死锁已消除（`B08-ASYNC-03/04/05`）；**仍未修**：无任务去重、`rebuildProjectStatisticsSummaryAsync` 无重试（失败仅日志）、无独立任务状态键与手工 HTTP 重建入口；重建持项目行锁期间，引用 `project` 的子表写入（评分、`project_group`、`project_scorer`、`submission_record` 等）与项目编辑会短暂等待（不同项目仅在项目行锁层面不互斥；摘要表共享索引并发/间隙锁未单独实测，大项目/长重建 `lock wait timeout` 未验证；既有锁序反转未修复）。详见 `docs/operations/statistics-consistency.md` §6.1 D4、§6.2 第 11 项。
- 登录/刷新未做暴力破解限流或账号锁定（建议网关/应用层补充）。
- SSE `/admin/monitor/stream` 的 `?accessToken=` 可能进入 nginx/代理访问日志（应脱敏/禁用查询串记录；长期评估一次性 SSE ticket）；`/actuator/health` 返回原生 `{"status":"UP"}` 且需 `super_admin`，非 health 端点默认未暴露/未验证。
- 严格单次 refresh 轮换在多标签未串行化时可能触发重登；`admin` 可查看/踢其他 `admin` 会话并重置非 `super_admin` 密码；服务层直调残留（`ReviewerGroupServiceImpl`/`MenuServiceImpl`/`GroupServiceImpl` 旧角色判断）；`/submissions` 未限制仅 `normal` 提交。
- `JWT_SECRET`、`FILE_RECEIPT_SECRET` 等占位默认值仅限本地；生产必须替换。`APP_CORS_ALLOWED_ORIGINS`、`AUTH_REFRESH_COOKIE_*`、`APP_SECURITY_TRUSTED_PROXIES` 与真实 HTTPS/nginx/LXC 行为未在本次验证（逻辑经 MockMvc + 隔离环境验证）。
- 测试环境 MyBatis SQL 日志走 stdout（`application-test.yml`），不是生产配置；生产请保持 `com.eval.gameeval` 非 DEBUG 或确认 SQL 参数日志不落盘。
- 请求 ID 仅覆盖 HTTP 请求线程（`@Async` 重算、调度任务、SSE 推送线程无 MDC）；`/admin/monitor/logs` 内存缓冲不含 requestId；无跨服务 traceId；构建/Schema 版本未结构化暴露；DB/Redis `DOWN` 分支未做故障注入实测。
- OpenAPI 契约：错误响应未逐接口建模、RBAC 角色未写入 operation（仅全局 bearerAuth + 登录/刷新例外）、导出接口无响应体 schema、SSE 仅默认 SseEmitter schema；未接外部 validator、未实测前端 TS 生成与真实反代/HTTPS 下 Swagger UI。

## 部署说明

生产部署资产在 `deploy/`（不修改 `src/main/resources` 的开发默认配置）：

- `deploy/docker-single/`：单机 Docker Compose（`mariadb` + `redis` + `redis-init` + `backend`）；数据库默认只绑定宿主机 `127.0.0.1:13306`；详见 [deploy/docker-single/README.md](./deploy/docker-single/README.md)。
- `deploy/lxc-multi-ct/`：LXC/Proxmox 多 CT 拆分部署（`CT-DB`、`CT-REDIS`、`CT-APP`）；详见 [deploy/lxc-multi-ct/README.md](./deploy/lxc-multi-ct/README.md)。
- `deploy/shared/`：权威 schema、Redis 持久化配置、初始化脚本；详见 [deploy/shared/README.md](./deploy/shared/README.md) 与 [deploy/README.md](./deploy/README.md)。
- `deploy/test/`：仅用于本地/CI 测试的隔离依赖，**不是生产部署模板**。

部署与运维必读：

- 部署总览、事件管理、配置一致性与安全基线：[deploy/README.md](./deploy/README.md)
- 备份/恢复、Redis 持久化、数据变更与版本回退限制：[docs/operations/backup-restore.md](./docs/operations/backup-restore.md)（演练记录：[backup-restore-drill-2026-12-23.md](./docs/operations/backup-restore-drill-2026-12-23.md)）
- Schema 与版本化迁移（B07 #31）：[docs/operations/database-migration.md](./docs/operations/database-migration.md)（B07 交付）；[docs/adr/0002-schema-authority-and-migrations.md](./docs/adr/0002-schema-authority-and-migrations.md)

## 相关文档

- 架构与模块职责：[ARCHITECTURE.md](./ARCHITECTURE.md)
- 工程规范与 Agent 修改/测试约束：[AGENTS.md](./AGENTS.md)
- 项目逻辑快速上手：[docs/project-logic-overview.md](./docs/project-logic-overview.md)（部分历史措辞可能落后，以 ARCHITECTURE 与源码为准）
- RBAC 权限矩阵与会话安全审计（B05 #30）：[docs/security/rbac-matrix.md](./docs/security/rbac-matrix.md)
- 架构决策记录：[docs/adr/README.md](./docs/adr/README.md)、[ADR-0001 认证/会话/响应契约](./docs/adr/0001-auth-session-and-response-contract.md)、[ADR-0002 Schema 权威与迁移](./docs/adr/0002-schema-authority-and-migrations.md)
- 依赖审计与升级路线（G04-B #34）：[docs/dependencies/dependency-audit-2026-12-23.md](./docs/dependencies/dependency-audit-2026-12-23.md)（批 1a 已实施；批 1b 桥接 / 批 2 目标待排期）
- 可观测性与部署诊断（G06-B #35）：[docs/operations/observability.md](./docs/operations/observability.md)（请求 ID 契约、日志检索、CORS 暴露头、DB/Redis 诊断与 Actuator 现状、限制与未验证项）
- 统计/异常标记/缓存一致性（B08 #32）：[docs/operations/statistics-consistency.md](./docs/operations/statistics-consistency.md)（口径、afterCommit 失效、AUTO/THRESHOLD 规则、异步任务状态、46 项测试矩阵、D0–D3 修复与未修项）
- OpenAPI 契约（F07-B #33）：[docs/api/README.md](./docs/api/README.md) 与契约快照 [docs/api/openapi.json](./docs/api/openapi.json)（生成/更新/校验命令与访问安全策略）
- 接口调用示例：[docs/api-call.md](./docs/api-call.md)、[docs/bug-fix/API_TEST.md](./docs/bug-fix/API_TEST.md)（历史记录，最新接口以源码为准）
- 历史设计/重构/问题记录：`docs/architectural-plan*.md`、`docs/refactor/`、`docs/bug-fix/`、`docs/redis/`、`docs/monitoring/`、`docs/测试方案/`
- 备份旧文档：[docs/db-backup.md](./docs/db-backup.md)（以 `docs/operations/backup-restore.md` 为准）

## 开发建议

- 新增接口优先复用统一响应模型 `ResponseVO<T>`、DTO 校验与 `GlobalExceptionHandler`；注意 HTTP 状态与业务 `code` 的既有约定（并发冲突 `409 + retryable`，500 `retryable=false`）。
- 涉及权限/归属逻辑时同步检查 `SecurityConfig`、`TokenAuthenticationFilter`、`RedisToken` 与对应 Service 校验，并更新 [docs/security/rbac-matrix.md](./docs/security/rbac-matrix.md) 与四角色矩阵测试；后端授权不得依赖前端路由。
- 修改 Redis Key/TTL 或缓存失效策略时同步更新 `RedisKeyUtil`、相关 `*CacheUtil`、预热/纠偏逻辑与 `ARCHITECTURE.md`。
- 写操作使用 `@Transactional(rollbackFor = Exception.class)`，事务内不要吞异常；异步/缓存副作用放到 `afterCommit`；并发依赖唯一约束并转换为明确错误。
- 修改 Schema 走 B07 迁移机制并更新权威 schema、测试夹具与备份/迁移文档；不要直接改生产库或手工修补汇总表。
- 改动前阅读 [AGENTS.md](./AGENTS.md) 的约束与检查清单；完成后按 [.github/PULL_REQUEST_TEMPLATE.md](./.github/PULL_REQUEST_TEMPLATE.md) 提供测试命令/结果、风险与回滚方案、关联 Issue。
