# GameEvalSys · 项目评分系统后端

[![Java 17](https://img.shields.io/badge/Java-17-BC4C20?style=flat-square)](pom.xml)
[![Spring Boot 3.2](https://img.shields.io/badge/Spring_Boot-3.2-43853D?style=flat-square&logo=springboot&logoColor=white)](pom.xml)
[![MariaDB 11.4](https://img.shields.io/badge/MariaDB-11.4-003545?style=flat-square&logo=mariadb)](deploy/test/docker-compose.yml)
[![Redis 7](https://img.shields.io/badge/Redis-7-B52824?style=flat-square&logo=redis&logoColor=white)](deploy/test/docker-compose.yml)

GameEvalSys 用于课程项目评审。教师可以配置评分标准、分配评审、收取作业并公布成绩。这个仓库提供 Java API，负责权限校验、分数计算、附件读取、统计导出和可选的 AI 辅助评审。

[快速开始](#快速开始) · [前端与上传网关](https://github.com/AleFlyX/GameEvalSys-Frontend) · [API 指南](docs/api/README.md) · [OpenAPI](docs/api/openapi.json) · [系统架构](ARCHITECTURE.md) · [部署](deploy/README.md)

## 两种评分流程

| 场景 | 谁来评分 | 结果如何产生 |
| --- | --- | --- |
| 小组项目评审 | 指定评审员，也可启用学生互评 | 按分类和指标逐项打分，服务端校验范围、汇总分数并生成项目统计。互评成员不能评价本组 |
| 个人作业评阅 | 管理员或获分配的评审员 | 学生上传并提交材料，教师查看附件、保存草稿、打回或确认最终分。学生只能看到已确认的成绩 |

两种流程共用项目和评分标准。**核心评分不依赖 AI**。超级管理员可以分别开启标准草稿、作业参考分、互评复核和统计报告。详见[业务流程与代码入口](docs/project-logic-overview.md)。

## 快速开始

以下命令在本仓库根目录用 Bash 执行，需要 **JDK 17、Docker Compose v2、OpenSSL 和 curl**。仓库自带 [Maven Wrapper](.mvn/wrapper/maven-wrapper.properties)。只想跑测试可直接跳到[测试与构建](#测试与构建)，无需在宿主机安装 JDK。

### 1. 启动隔离的 MariaDB 和 Redis

首次运行时在仓库外生成本机凭据。后续复用这两个文件。只在个人开发机上使用这套配置，且只使用合成数据。下面的 `source` 命令会执行文件内容，已有同名文件时请先确认它们由你自己创建。

```bash
config_dir="$HOME/.config/gameeval"
(
  set -eC
  umask 077
  mkdir -p "$config_dir"
  if [ ! -f "$config_dir/db.env" ]; then
    printf 'export MARIADB_ROOT_PASSWORD=%s\nexport REDIS_TEST_PASSWORD=%s\n' \
      "$(openssl rand -hex 24)" "$(openssl rand -hex 24)" > "$config_dir/db.env"
  fi
  if [ ! -f "$config_dir/signing.env" ]; then
    printf 'export JWT_SECRET=%s\nexport FILE_RECEIPT_SECRET=%s\n' \
      "$(openssl rand -hex 24)" "$(openssl rand -hex 24)" > "$config_dir/signing.env"
  fi
)
source "$config_dir/db.env"
source "$config_dir/signing.env"
export MARIADB_TEST_PORT=13307 REDIS_TEST_PORT=16381 TEST_DB_NAME=gameeval_local
docker compose -p gameeval-local -f deploy/test/docker-compose.yml up -d --wait
```

这里复用[测试依赖模板](deploy/test/docker-compose.yml)，通过独立项目名、端口和库名与自动化测试隔离。MariaDB 首次初始化会导入[安装脚本](deploy/shared/mariadb/01-schema.sql)，应用启动时 Flyway 继续执行[版本迁移](src/main/resources/db/migration)。已有独立空库也可以直接交给 Flyway，账号需要 DDL 和 `EVENT` 权限。正式部署还要启用 MariaDB 事件调度器，见[迁移手册](docs/operations/database-migration.md)。

### 2. 启动 API 并创建首个管理员

继续使用同一个终端。示例使用本地 HTTP 和前端的同源代理。首次启动时输入自定的本地管理员密码（6–100 个字符，不含空格），输入过程不回显。

```bash
export SPRING_DATASOURCE_URL="jdbc:mariadb://127.0.0.1:$MARIADB_TEST_PORT/$TEST_DB_NAME?serverTimezone=Asia/Shanghai"
export SPRING_DATASOURCE_USERNAME=root SPRING_DATASOURCE_PASSWORD="$MARIADB_ROOT_PASSWORD"
export SPRING_DATA_REDIS_HOST=127.0.0.1 SPRING_DATA_REDIS_PORT="$REDIS_TEST_PORT"
export SPRING_DATA_REDIS_PASSWORD="$REDIS_TEST_PASSWORD" SPRING_DATA_REDIS_DATABASE=1
export SERVER_ADDRESS=127.0.0.1 AUTH_REFRESH_COOKIE_SECURE=false AUTH_REFRESH_COOKIE_SAME_SITE=Lax
export APP_ADMIN_INIT_ENABLED=true APP_ADMIN_INIT_USERNAME=local_admin
read -rsp '本地管理员密码: ' APP_ADMIN_INIT_PASSWORD
printf '\n'
export APP_ADMIN_INIT_PASSWORD
./mvnw spring-boot:run
```

[AdminInitializer](src/main/java/com/eval/gameeval/init/AdminInitializer.java) 只在没有用户时创建账号。以后启动可将 `APP_ADMIN_INIT_ENABLED` 设为 `false`，省略密码输入。修改初始化变量不会重置已有密码。若配置了 `APP_ADMIN_INIT_PASSWORD_HASH`，优先使用该 BCrypt 哈希。

### 3. 验证服务

另开终端，检查受保护的接口是否按预期拒绝匿名请求。

```bash
curl -sS -o /dev/null -w '%{http_code}\n' http://localhost:8080/auth/me
```

预期为 **401**，说明请求已到达认证层。再按[前端说明](https://github.com/AleFlyX/GameEvalSys-Frontend)启动页面，在 [本地登录页](http://localhost:5173/login) 用 `local_admin` 和刚才设置的密码登录。确认 `/auth/me` 与 `/auth/routes` 返回业务码 200，且页面显示菜单。

按 Ctrl+C 停止 Java。需要暂停本次依赖时，在原终端运行 `docker compose -p gameeval-local -f deploy/test/docker-compose.yml stop`。下次从第 1 步重新加载环境并启动。

## 前后端联调

前后端分别发布。联调功能分支时，请先确认两端都支持所需功能，尤其是答辩材料选交和对象存储。浏览器通过 Vite 或 Nginx 访问两个服务。

| 浏览器请求 | 开发环境目标 | 代理规则 |
| --- | --- | --- |
| `/api/v1/auth/me` | `http://localhost:8080/auth/me` | 去掉 `/api/v1`，Java 接口从根路径开始 |
| `/api/upload/direct` | `http://localhost:3001/api/upload/direct` | 保留 `/api/upload`，由前端仓库的 `upload-bff` 处理 |

- **登录与刷新**　登录返回访问令牌和 `sid`，刷新还需要 HttpOnly Cookie。默认 Cookie 路径为 `/api/v1/auth/refresh`。客户端直连 Java 时改用 `AUTH_REFRESH_COOKIE_PATH=/auth/refresh`。刷新会轮换令牌，请串行发送刷新请求。
- **业务结果**　同时检查 HTTP 状态和 JSON 中的 `code`。评分并发冲突可能返回 HTTP 200、`code=409`、`retryable=true`。仅在明确允许时重试同一幂等请求。排查错误时保留响应头 `X-Request-Id`，详见[请求追踪](docs/operations/observability.md)。
- **接口文档**　可直接查看[离线快照](docs/api/openapi.json)。在线 `/v3/api-docs`、`/swagger-ui.html` 和 `/actuator/health` 仅超级管理员可访问。`OPENAPI_ENABLED=false` 会关闭在线接口文档。

### 作业附件与 AI

1. 上传网关与 Java 需使用相同的 `JWT_SECRET` 和相同的 `FILE_RECEIPT_SECRET`。两种密钥独立生成。上述示例仅需与网关共享 `signing.env`。文件上传成功后，前端还要携带回执调用 `POST /submissions`。
2. 本地存储时，Java 的 `AI_SUBMISSION_UPLOAD_DIR` 必须能只读访问网关的 `UPLOAD_DIR`。两个仓库并列时，可在启动 Java 前设置 `export AI_SUBMISSION_UPLOAD_DIR="$PWD/../GameEvalSys-Frontend/upload-bff/uploads"`。关闭 AI 后仍需读取附件。
3. 使用私有 S3 桶或 RustFS 时，先配置 Java 读取，再开启网关写入。已有文件的迁移、回读校验与回退见[对象存储手册](deploy/rustfs/README.md)。
4. 启用 [AI 辅助评分](deploy/README.md#ai-评分辅助)前，请核对模型端点、数据授权、材料范围和预算。模型可收到提交说明和材料节选，正文中的身份信息需要另行检查。AI 参考分由教师审核后才能用于最终成绩。

## 测试与构建

在**新终端**执行，避免继承联调环境变量。容器测试脚本使用 Docker 主机网络，默认连接独立的 MariaDB `13306/gameeval_test` 和 Redis `16380`（DB 1）。请勿指向共享服务。

| 任务 | 在仓库根目录执行 |
| --- | --- |
| 校验安装脚本与迁移的一致性 | `./deploy/shared/mariadb/check-schema-sync.sh` |
| 运行单项集成测试 | `./scripts/run-backend-tests.sh test -Dtest=ScoringStandardIntegrationTest` |
| 检查 OpenAPI 快照 | `./scripts/export-openapi.sh --check` |
| 执行完整测试、打包和覆盖率检查 | `./scripts/run-backend-tests.sh clean verify` |
| 用本机 JDK 快速打包，跳过测试 | `./mvnw -B -ntp clean package -DskipTests` |

[后端 CI](.github/workflows/ci.yml) 还会在临时副本上测试 Schema 检查脚本。Surefire 报告位于 `target/surefire-reports/`，JaCoCo 报告位于 `target/site/jacoco/index.html`，行覆盖率门槛见 [pom.xml](pom.xml)。

## 部署与维护

| 任务 | 入口 |
| --- | --- |
| 选择部署方式 | [单机 Docker Compose](deploy/docker-single/README.md) · [LXC 多容器](deploy/lxc-multi-ct/README.md) · [配置清单](deploy/README.md) |
| 升级或恢复数据 | [迁移顺序](docs/operations/database-migration.md) · [备份与恢复](docs/operations/backup-restore.md) · [统计一致性](docs/operations/statistics-consistency.md) |
| 审查授权和已知风险 | [角色与权限矩阵](docs/security/rbac-matrix.md) · [依赖审计记录](docs/dependencies/dependency-audit-2026-12-23.md) |
| 参与开发 | [源码导读](docs/project-logic-overview.md) · [架构决策](docs/adr/README.md) · [开发约定](AGENTS.md) · [PR 模板](.github/PULL_REQUEST_TEMPLATE.md) |

部署时替换所有示例凭据，使用独立数据库账号和 HTTPS。保持 Cookie 的 `Secure` 属性，限制 `APP_CORS_ALLOWED_ORIGINS` 和 `APP_SECURITY_TRUSTED_PROXIES`。请勿将本地密钥、用户数据、附件或数据库备份提交到 Git。
