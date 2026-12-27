# 可观测性与部署诊断（G06-B #35）

> 基线：2026-12-23，后端 `0.0.1-SNAPSHOT`（Spring Boot 3.2.12）。本文覆盖**请求 ID 关联**、**日志检索**、**CORS 暴露头**、**数据库/Redis 诊断现状**、**构建与 Schema 版本信息现状**以及限制与未验证项。
> 相关文档：架构见 [ARCHITECTURE.md](../../ARCHITECTURE.md)（§4.1 请求链路、§4.6 监控与 SSE）；权限与敏感信息边界见 [docs/security/rbac-matrix.md](../security/rbac-matrix.md)；备份恢复见 [backup-restore.md](./backup-restore.md)；Schema 与迁移见 [database-migration.md](./database-migration.md)。

## 1. 结论速览

| 能力 | 现状 | 代码/配置位置 |
|---|---|---|
| 请求 ID 生成/校验/回写 | 已实现：`X-Request-Id`，安全字符集 `[A-Za-z0-9._-]{8,64}`，非法/缺失生成 UUID；响应头全路径回写 | `src/main/java/com/eval/gameeval/interceptor/RequestIdFilter.java` |
| 日志关联 | 已实现：请求线程 MDC `requestId` + Logback pattern `[%X{requestId:-}]`；`@LogRecord`、异常日志等自动携带 | `RequestIdFilter`、`src/main/resources/logback-spring.xml` |
| 错误响应关联 | 已实现（响应头）：400/401/403/404/500 及业务错误均带 `X-Request-Id`；**响应体结构未改动** | `RequestIdFilter`、既有 `GlobalExceptionHandler` 等 |
| CORS 头 | 已实现：允许请求头 `X-Request-Id`（`allowedHeaders("*")`），实际响应通过 `Access-Control-Expose-Headers: X-Request-Id` 暴露 | `src/main/java/com/eval/gameeval/config/CorsConfig.java` |
| 数据库/Redis 诊断 | 已具备（未新增接口）：`/admin/monitor/health`、`/datasource`、`/redis`、`/config` + `/actuator/health`；仅 `super_admin` | `SystemMonitorController`、`SystemMonitorServiceImpl`、`SecurityConfig` |
| 构建/部署版本 | `APP_VERSION` 环境变量 → `/admin/monitor/overview.appVersion`（当前默认 `0.0.1-SNAPSHOT`） | `application.yml`、部署 compose |
| 数据库 Schema 版本 | **未结构化为监控字段**；通过 `flyway_schema_history` 或启动日志确认 | Flyway、`docs/operations/database-migration.md` |

> 本次变更范围：新增 `RequestIdFilter`、`CorsConfig` 增加 `exposedHeaders`、`logback-spring.xml` pattern 增加 `[%X{requestId:-}]`、新增测试与本文档。**未修改** `SecurityConfig`、JWT/评分/权限逻辑、`ResponseVO` 结构、监控接口实现，也未引入新依赖。

## 2. 请求 ID 契约（前后端）

### 2.1 服务端规则

- **头名称**：请求头与响应头均为 `X-Request-Id`（HTTP 头大小写不敏感；服务端统一输出 `X-Request-Id`）。
- **可沿用格式**：`^[A-Za-z0-9._-]{8,64}$`（仅字母、数字、`.`、`_`、`-`，长度 8–64）。例如 `client-abc_123.XYZ`、`req.2026-12-23_0102`。
- **缺失/非法处理**：由后端 `UUID.randomUUID()` 生成（36 字符，如 `3f2c1a9e-8b7d-4c6e-9f10-2a4b6c8d0e12`）。非法值**不会**回显，避免日志/响应头注入（换行、空格、引号、`/`、`:`、`;`、`$`、非 ASCII 等均视为非法）。
- **执行顺序**：`RequestIdFilter` 为 `OncePerRequestFilter`，以 `Ordered.HIGHEST_PRECEDENCE` 注册，位于 Spring Security 过滤链之前。因此：
  - 成功响应、业务错误（HTTP 200 + `code=4xx/5xx`）、参数错误 400、未认证 401、无权限 403、未知路由 404、未预期异常 500、CORS 拒绝 403 均携带 `X-Request-Id`；
  - CORS 预检（`OPTIONS`）同样会生成/回写该头（预检响应本身不暴露业务头）。
- **MDC**：请求处理期间写入 SLF4J MDC，key 为 `requestId`；请求结束后（含抛异常）在 `finally` 中 `MDC.remove("requestId")`，**只移除自身 key**，不会清理其他组件的 MDC，也不会因 Servlet 线程复用而串号。
- **请求属性**：`com.eval.gameeval.interceptor.RequestIdFilter.requestId`（供后续过滤器/组件读取）。
- **用途边界**：请求 ID 仅用于日志/响应关联，**不参与认证、授权、幂等或业务判断**；不要在请求 ID 中放入 Token/用户数据等敏感信息。

### 2.2 响应示例

```http
HTTP/1.1 500
X-Request-Id: 3f2c1a9e-8b7d-4c6e-9f10-2a4b6c8d0e12
Content-Type: application/json

{"code":500,"message":"服务器内部错误，请稍后重试","data":null,"retryable":false}
```

```http
HTTP/1.1 403
X-Request-Id: client-abc_123.XYZ
Content-Type: application/json

{"code":403,"message":"权限不足，禁止访问","data":null}
```

- 响应体保持既有 `ResponseVO` 结构（`code/message/data`，并发冲突/500 可带可选 `retryable`）；**未在错误体新增 `requestId` 字段**，客户端从响应头读取。
- 业务错误仍可能是 HTTP 200 + 业务 `code`（如登录失败 `code=401`、权限业务错误等），响应头同样带 `X-Request-Id`，需同时判断 HTTP 状态与 `code`（见 `docs/security/rbac-matrix.md` §2.2）。

### 2.3 前端配合（对应前端 G06-F #23）

1. **请求拦截器**：为每次请求生成/携带 `X-Request-Id`。优先 `crypto.randomUUID()`；非安全上下文可用 `Date.now().toString(36) + Math.random().toString(36).slice(2, 10)` 等满足 `[A-Za-z0-9._-]{8,64}` 的随机值。若业务需要把一次用户操作的重试串起来，可复用同一 ID；普通重试建议每次生成新 ID（服务端每次请求只记录一个 ID）。
2. **响应拦截器**：读取 `response.headers['x-request-id']`（跨域时必须由后端 `Access-Control-Expose-Headers` 暴露，已配置）。请求失败（网络错误无响应时使用本地生成的 ID）在错误提示/控制台日志中展示该 ID，例如：`请求失败（请求 ID: <id>），请将此 ID 提供给管理员排查`。
3. **不要**依赖请求 ID 做鉴权或幂等键；不要把它作为用户可见的敏感信息载体。
4. 前端通过同源反代访问时 CORS 不生效，但响应头仍会被浏览器保留并可读取；直连跨域后端时需保证 `APP_CORS_ALLOWED_ORIGINS` 包含前端 Origin。

参考伪代码：

```js
// request interceptor
const requestId = (crypto?.randomUUID?.() ?? fallbackId()).replace(/[^A-Za-z0-9._-]/g, '')
config.headers['X-Request-Id'] = requestId
config.__requestId = requestId

// response interceptor (success & error)
const serverId = response?.headers?.['x-request-id'] ?? config.__requestId
console.error(`[requestId=${serverId}]`, error)
```

### 2.4 代理/网关

- 反向代理默认透传请求头，`X-Request-Id` 可原样到达后端；后端回写的 `X-Request-Id` 也会透传回浏览器。
- 仓库内**未包含 nginx 配置**；若希望访问日志也带请求 ID，需在 nginx 的 `log_format` 中加入 `$http_x_request_id`（例如 `request_id=$http_x_request_id`），并确认未在 `X-Request-Id` 中记录敏感值。该配置未在本次验证（见 §6）。

## 3. 日志关联与检索

### 3.1 日志格式

`src/main/resources/logback-spring.xml` 的控制台 pattern 已加入 `[%X{requestId:-}]`：

```text
%d{yyyy-MM-dd HH:mm:ss} [%thread] %-5level %logger{50} [%X{requestId:-}] - %msg%n
```

示例（有 requestId）：

```text
2026-12-23 21:05:12 [http-nio-8080-exec-3] INFO  com.eval.gameeval.aspect.LogAspect [client-abc_123.XYZ] - 【SystemMonitor】查询服务监控总览信息 - 方法开始执行: SystemMonitorController.getOverview，参数: []
2026-12-23 21:05:12 [http-nio-8080-exec-3] DEBUG c.e.gameeval.interceptor.TokenAuthenticationFilter [client-abc_123.XYZ] - Authentication set for user ID: 1
2026-12-23 21:05:12 [http-nio-8080-exec-3] ERROR c.e.g.exception.GlobalExceptionHandler [3f2c1a9e-8b7d-4c6e-9f10-2a4b6c8d0e12] - 未预期的运行时异常
```

非请求线程（启动、定时任务、`@Async`、SSE 推送线程）无 MDC，输出空标记 `[]`：

```text
2026-12-23 21:00:00 [scheduling-1] INFO  c.e.g.init.CacheMaintenanceScheduler [] - ...
```

- 日志时间戳为 JVM 默认时区（部署 compose 通过 `TZ` 环境变量设置；测试容器未设置 `TZ` 时为 UTC，故测试日志可能显示 UTC 时间）；业务时间字段由 `app.time-zone`（默认 `Asia/Shanghai`）决定，二者不要混淆。
- 根级别保持 `INFO`；`CONSOLE` 与 `RECENT_WARN_ERROR`（WARN+ 内存环形缓冲）两个 appender 保持不变。
- **所有在 HTTP 请求线程内产生的日志**都会自动带同一 requestId：`@LogRecord` 操作日志（`LogAspect` 的开始/结束/异常）、`GlobalExceptionHandler` 的 4xx/5xx 日志、`TokenAuthenticationFilter` 的认证日志、Service/Mapper 异常日志等。
- > 说明：`src/main/resources/application.yml` 中的 `logging.pattern.console` 目前**不生效**（被 `logback-spring.xml` 内定义的本地属性 `CONSOLE_LOG_PATTERN` 覆盖）。本次已实测：仅保留 `logback-spring.xml` 的修改时，活跃的 CONSOLE pattern 仍包含 `[%X{requestId:-}]`。若未来改用 `logging.config` 指向其他日志配置，需自行加入该片段；否则日志将不带 requestId。

### 3.2 按请求 ID 检索

后端日志仅输出到 stdout（无文件 appender），由容器运行时/系统日志驱动收集：

```bash
# 单机 Docker（deploy/docker-single）
cd deploy/docker-single
docker compose logs backend | grep -F '[<request-id>]'
docker compose logs -f --tail=500 backend | grep -F '[<request-id>]'

# LXC 多 CT（deploy/lxc-multi-ct，在 CT-APP 上）
docker compose logs --tail=1000 backend | grep -F '[<request-id>]'
```

- 用 `grep -F`（固定字符串）匹配 `[<request-id>]`，避免 `.` 等被当作正则。
- 典型排查链路：从响应头/前端错误提示拿到 `X-Request-Id` → 在 backend 日志中按 `[<id>]` 过滤 → 定位同一请求的 `LogAspect`、异常堆栈与业务日志。若 500 响应：`GlobalExceptionHandler` 的错误日志与堆栈带同一 ID。若为业务错误（HTTP 200 + `code`）或参数校验 400：按 ID 查 `@LogRecord` 日志（部分接口）与相关服务日志。
- 多实例部署时需在日志聚合平台按 requestId 跨实例检索；本仓库未提供日志采集配置。

### 3.3 敏感信息边界

- 请求 ID 本身不引入敏感数据；日志脱敏保持既有实现：`AuthController` 登录/刷新/登出不用 `@LogRecord`，其他 `@LogRecord` 经 `SensitiveDataMasker` 脱敏（密码/Token/Cookie/Authorization/secret 等）。
- 集成测试断言：带 `X-Request-Id` 的监控接口日志包含 requestId 且**不包含 Access Token**（`RequestIdWebIntegrationTest#businessLogsCarryRequestIdFromMdc`）。
- SSE `/admin/monitor/stream` 的 `?accessToken=` 既有风险与注意事项不变（见 `docs/security/rbac-matrix.md` §10.4）；请求 ID 机制不改变该行为。

### 3.4 内存日志缓冲（`/admin/monitor/logs`）的限制

`RecentWarnErrorLogAppender` 仅把所有 WARN+ 日志的格式化消息（+ 异常类名/消息，截断到 240 字符）写入内存环形缓冲（最多 5 条），**不包含 MDC/requestId**，重启即失，`GET /admin/monitor/logs?limit=N`（`N` 最大 20）仅读取该缓冲。需要按 requestId 检索完整日志时，请使用容器 stdout 日志或日志采集系统。

## 4. CORS 头

`CorsConfig` 基于 `app.cors.allowed-origins`（环境变量 `APP_CORS_ALLOWED_ORIGINS`）配置允许来源；本次仅新增：

- 响应暴露头：`Access-Control-Expose-Headers: X-Request-Id`（白名单分支与 `*` 分支均配置）；
- 请求头：沿用 `allowedHeaders("*")`，`X-Request-Id` 已被允许，预检会回显请求的 `Access-Control-Request-Headers`（含 `x-request-id`）。

既有策略保持不变：`allowCredentials=true`、允许方法 `GET/POST/PUT/DELETE/OPTIONS`、`maxAge=3600`；来源白名单默认 `http://localhost:5173,http://localhost,http://192.168.1.151:8999,http://192.168.1.151:8899,http://192.168.175.1:5173`；仅当显式配置 `*` 时退化为 `allowedOriginPatterns("*")`（生产禁止 `*`）。

允许来源的预检示例：

```http
OPTIONS /auth/me HTTP/1.1
Origin: http://localhost:5173
Access-Control-Request-Method: GET
Access-Control-Request-Headers: authorization,content-type,x-request-id

HTTP/1.1 200
Access-Control-Allow-Origin: http://localhost:5173
Access-Control-Allow-Credentials: true
Access-Control-Allow-Methods: GET
Access-Control-Allow-Headers: authorization,content-type,x-request-id
X-Request-Id: 4d7e...
```

实际跨域响应示例：

```http
HTTP/1.1 200
Access-Control-Allow-Origin: http://localhost:5173
Access-Control-Allow-Credentials: true
Access-Control-Expose-Headers: X-Request-Id
X-Request-Id: cors-probe-0001
```

未列入白名单的 Origin 仍返回 403，且不带 `Access-Control-Allow-Origin`/`Access-Control-Expose-Headers`；响应仍带 `X-Request-Id` 便于服务端关联（浏览器端读不到，因为跨域未放行）。

> 浏览器规范下，预检的 `Access-Control-Allow-Headers` 若使用通配符 `*` 且带凭据会受限；Spring 会回显实际请求的头列表，因此 `x-request-id` 可正常通过（已由集成测试验证）。

## 5. 数据库与 Redis 故障诊断

### 5.1 现有监控与 Actuator 能力（本次核对，未新增/修改接口）

**权限**：`/admin/monitor/**` 与 `/actuator/**` 在 `SecurityConfig` 中仅 `ROLE_super_admin` 可访问；未认证 401、`admin/scorer/normal` 403（既有 RBAC 矩阵测试 + 本次 `RequestIdWebIntegrationTest` 复核）。本次未修改任何权限规则。

| 端点 | 关键字段 | 诊断用途 |
|---|---|---|
| `GET /admin/monitor/health` | `overallStatus`（`UP`/`DEGRADED`/`DOWN`）、`datasourceStatus`（`UP`/`DOWN`）、`redisStatus`（`UP`/`DOWN`）、`message` | 一眼判断 DB / Redis 是否正常：两者均 UP → `UP`；仅一个 UP → `DEGRADED`；均 DOWN → `DOWN`。`message` 为固定摘要（“数据库和 Redis 均正常”/“数据库或 Redis 存在异常”），具体组件异常看两个 status 字段 |
| `GET /admin/monitor/datasource` | `status`、`message`（“连接正常”/“连接校验失败”或异常摘要，≤120 字符）、`jdbcType`、`jdbcUrlMasked`（已去掉查询参数）、`driverClassName`、`usernameMasked`（如 `r***t`）、连接池 `activeConnections`/`idleConnections`/`totalConnections`/`maximumPoolSize`/`minimumIdle`/`threadsAwaitingConnection` | DB 连接是否可用、错误摘要、连接池是否耗尽/等待 |
| `GET /admin/monitor/redis` | `status`、`message`（“连接正常”/异常摘要，≤120 字符）、`ping`（正常为 `PONG`）、`host`/`port`/`database`/超时与连接池配置 | Redis 连通性（实际执行 `PING`）与配置摘要 |
| `GET /admin/monitor/config` | 脱敏后的 JDBC/Redis 配置摘要 | 核对部署配置是否指向预期主机/库（无口令） |
| `GET /admin/monitor/logs?limit=N` | 最近 WARN+ 内存日志（默认 5，最多 20） | 快速看最近告警（无 requestId，重启丢失） |
| `GET /admin/monitor/overview` / `dashboard` / `jvm` / `os` / `stream` | 应用版本、运行时长、JVM/OS 指标、SSE 推送等 | 运行态总览；`appVersion` 来自 `APP_VERSION` |
| `GET /actuator/health` | 原生 `{"status":"UP"}`（不展开组件明细） | Spring Boot 聚合健康状态；仅 `super_admin`；未认证 401、非 super_admin 403；返回体不含 datasource/redis/jdbc 明细（已测试） |

说明：

- 监控响应**不包含**数据库/Redis 口令；`jdbcUrlMasked` 不包含 `?useUnicode=...` 等查询参数与凭据；`usernameMasked` 只显示首尾字符。`host`/`port`/`database` 属于运维必要信息，仅 `super_admin` 可见。
- 故障时 `datasource`/`redis` 的 `message` 取异常消息并截断到 120 字符；极端情况下原始异常消息可能包含数据库账号/主机（不含口令），仅 `super_admin` 可见（见 §6 残余风险）。
- `/actuator/health` 未配置 `management.*`（默认仅暴露 `health`，`show-details=never`）；其他 Actuator 端点默认未暴露/未验证，**不要在未评估安全规则前开启**。
- 未做 DB/Redis 故障注入端到端演练：`UP` 路径、权限、脱敏由自动化测试覆盖；`DOWN`/`DEGRADED` 分支由 `SystemMonitorServiceImpl` 源码审查确认（`buildDataSource` 捕获 `SQLException` 置 `DOWN` 并填充 `message`；`buildRedis` 捕获异常置 `DOWN`；`buildHealth` 组合状态）。`/actuator/health` 在 DB/Redis 故障时按 Spring Boot 自动配置推断会变为 `DOWN`，但未实测。

### 5.2 常见故障判定与处置

| 现象 | 判定方式 | 处置方向 |
|---|---|---|
| 所有业务接口返回 401/登录失败，或响应异常 | `/admin/monitor/health` 的 `redisStatus=DOWN`；`/admin/monitor/redis` 的 `ping` 异常/`status=DOWN`、`message` 有连接或认证错误 | 检查 Redis 容器/服务、`SPRING_DATA_REDIS_*`、网络与密码；Redis 恢复后会话/缓存可能需重新建立（Redis 丢失后所有用户需重新登录，业务数据不受影响）。参考 [backup-restore.md](./backup-restore.md) Redis 持久化与恢复章节 |
| 接口大面积 500/`DataAccessException`、登录认证失败 | `/admin/monitor/health` 的 `datasourceStatus=DOWN`；`/admin/monitor/datasource` 的 `status=DOWN`、`message` 为连接失败/认证失败/超时；`threadsAwaitingConnection` 持续 >0 表示连接池等待 | 检查 MariaDB 容器/服务、`SPRING_DATASOURCE_*`、库是否存在、账号授权；查看后端日志中 `GlobalExceptionHandler` 的“数据库访问异常”堆栈；参考 [backup-restore.md](./backup-restore.md) 与 [database-migration.md](./database-migration.md) §7 |
| `/admin/monitor/health` 为 `DEGRADED` | 看 `datasourceStatus` 与 `redisStatus` 哪个为 `DOWN`；叠加 `datasource`/`redis` 的 `message` 定位 | 按对应组件处置；注意 Redis 故障时部分缓存降级但认证依赖 Redis + 每请求 DB 校验；DB 故障时认证与业务读写均受影响 |
| 单次请求失败，需要定位原因 | 从响应头/前端错误提示拿 `X-Request-Id`；按 §3.2 在 backend 日志过滤 | 结合 `LogAspect`、异常堆栈与请求路径/时间定位；必要时复现并带上同一 ID |
| 怀疑配置错误（连错库/Redis） | `/admin/monitor/config` 的脱敏摘要（主机/端口/库名/驱动）；`/admin/monitor/overview.appVersion` | 核对部署 `.env`/compose 环境变量；修改后需重建容器（`restart` 不会应用新环境变量，见 [deploy/README.md](../../deploy/README.md)） |

<a id="rubric-audit"></a>
### 5.3 排查 AI 打分标准草稿失败

在有只读权限的 MariaDB 会话中按操作时间核对最近登记的 20 次草稿生成或调整。每次预留调用占一行，已登记但未预留的请求也会显示。时间为上海时间，耗时含本地处理。只查询状态和用量，无需复制请求正文或密钥。

```sql
SELECT r.id, r.started_at, r.status, r.error_code, c.attempt,
       c.status AS usage_status, c.input_tokens, c.output_tokens,
       TIMESTAMPDIFF(MICROSECOND, c.started_at, c.ended_at) DIV 1000 AS call_ms
FROM (SELECT id, started_at, status, error_code FROM ai_generation_run
      WHERE feature = 'RUBRIC' ORDER BY id DESC LIMIT 20) r
LEFT JOIN ai_generation_call c ON c.run_id = r.id AND c.batch_no = 0
ORDER BY r.id DESC, c.attempt;
```

`error_code` 是整次生成的最终状态。旧记录中的 `AI_UNAVAILABLE` 无法还原具体原因。用量为 `UNKNOWN` 表示未能确认，不能按零消耗处理。

| 诊断码 | 判断和处理 |
|---|---|
| `AI_OUTPUT_TRUNCATED` | 模型以 `length` 结束。按 attempt 核对是否已扩容一次。用量可信且未能恢复时，草稿返回 HTTP 422。可先关闭「生成分档说明」，核对输出上限与模型上下文容量。 |
| `AI_OUTPUT_EMPTY` / `AI_OUTPUT_REFUSED` | 正文为空或模型拒答。检查是否仅有推理内容、过滤标记或拒答字段。 |
| `AI_NO_CHOICE` / `AI_MULTIPLE_CHOICES` / `AI_CONTENT_FORMAT` | 请核对网关是否返回单个候选和字符串正文。 |
| `AI_FINISH_MISSING` / `AI_FINISH_UNEXPECTED` | 缺少有效结束标记，或结束原因不受支持。正常完成应返回 `stop`。 |
| `AI_PROVIDER_ERROR` / `AI_RESPONSE_INVALID` / `AI_RESPONSE_TOO_LARGE` | 网关返回错误对象、响应无法按单个 JSON 解析或超过 256 KiB。 |
| `AI_HTTP_数字` / `AI_PROVIDER_IO` | 上游 HTTP 状态异常或传输失败。408、504 仍归为 `AI_TIMEOUT`，429 仍归为 `AI_QUOTA_EXCEEDED`。 |
| `AI_OUTPUT_INVALID` | 完整正文经一次修复仍未通过校验。核对指标满分之和、名称和分档连续性。 |

## 6. 构建版本、部署版本与数据库 Schema 版本现状

- **构建/部署版本**：`app.version`（`APP_VERSION` 环境变量，默认 `0.0.1-SNAPSHOT`）在 `/admin/monitor/overview.appVersion` 返回；`deploy/docker-single` 与 `deploy/lxc-multi-ct/ct-backend` 的 compose 已透传 `APP_VERSION`。生产发布时应把 `APP_VERSION` 设为发布标签/提交（具体以部署记录与镜像标签为准）；仓库当前**未**生成 `git commit`/`build-info` 字段，也未将其放入监控响应。
- **数据库 Schema 版本**：由 Flyway 管理（当前 V5，完整迁移链见 [迁移手册](./database-migration.md)；`spring.flyway` 配置见 `application.yml`）。查询前**必须先选择数据库**（连接时指定库名如 `mariadb -D gameeval` / `mariadb ... gameeval`，或在语句前执行 `USE gameeval;`）；否则 MariaDB 会报 `ERROR 1046 (3D000): No database selected`。查询方式：

  ```sql
  USE gameeval;
  SELECT installed_rank, version, description, type, success, installed_on
  FROM flyway_schema_history
  ORDER BY installed_rank;
  ```

  - 全新安装或升级至 V5 后应有 V1 和 V2–V5 成功记录。空库的 V1 类型为 `SQL`，预装库为 `BASELINE`。
  - 启动日志中可检索 Flyway 输出：`docker compose logs backend | grep -iE 'flyway|migrat|baseline|up to date'`。
  - 当前 `/admin/monitor/health` **未**返回结构化 `schemaVersion` 字段（未在本次范围新增，避免改动监控接口与 VO）；Schema 迁移与失败恢复以 [database-migration.md](./database-migration.md) 为准。
- **未做**：结构化 `buildVersion`/`schemaVersion`/`gitCommit` 暴露、Actuator `info` 端点、健康检查组件明细（`show-details` 保持关闭，避免向监控端点暴露内部信息）。

## 7. 限制与未验证项

1. **请求 ID 不写入响应体**：保持 `ResponseVO` 的 `code/message/data`（+可选 `retryable`）兼容，客户端只能从 `X-Request-Id` 响应头读取；前端需按 §2.3 配合。
2. **无跨服务/跨线程追踪**：未引入 OpenTelemetry/Micrometer Tracing；没有 traceId/span 传播。后端未调用其他业务服务；若未来调用上传 BFF 等下游，需另行透传 `X-Request-Id`（当前未实现）。
3. **异步与调度线程无 requestId**：`@Async` 重算任务（统计汇总、恶意标记）、`ScheduledExecutorService`（SSE 推送、缓存维护/预热/纠偏）等不在 HTTP 请求线程，MDC 不继承，日志为 `[]`；`system-monitor-sse` 线程推送的 SSE 事件也不含 requestId。
4. **SSE 流**：`/admin/monitor/stream` 建连响应头会带 `X-Request-Id`，但后续事件数据与推送日志无请求 ID；EventSource 也无法自定义 `X-Request-Id` 请求头（仅支持 `?accessToken=` 回退，见 rbac-matrix §10.4）。
5. **`/admin/monitor/logs` 不含 requestId**：内存缓冲仅存最近 5 条 WARN+ 文本（240 字符截断），重启丢失；完整检索依赖容器 stdout/日志采集。
6. **无文件 appender**：日志只写 stdout；Docker/系统日志驱动的轮转与保留策略决定可检索窗口，重建容器可能丢失历史日志。生产应配置日志轮转/集中采集（本仓库未包含该配置）。
7. **`application.yml` 的 logging pattern 未同步**：其 `logging.pattern.console` 目前被 `logback-spring.xml` 覆盖而不生效（已实测）；若改用其他日志配置需补 `[%X{requestId:-}]`。
8. **DB/Redis 故障注入未端到端实测**：`DOWN`/`DEGRADED` 分支与 `/actuator/health` 的故障表现基于源码审查/框架默认行为推断；非 `health` Actuator 端点未暴露、未验证。
9. **Schema/构建版本未结构化暴露**：需通过 Flyway 历史表/启动日志与 `APP_VERSION`/部署记录确认；`/admin/monitor/health` 无 `schemaVersion`。
10. **代理访问日志未关联 requestId**：仓库不含 nginx 配置；如需在 access log 中记录，需要自行配置 `$http_x_request_id`（未验证）。
11. **监控错误摘要**：`datasource`/`redis` 的 `message` 为原始异常消息截断（≤120 字符），可能包含数据库账号或主机名（不含口令）；仅 `super_admin` 可见。若对外暴露监控或新增权限，应先做异常消息脱敏。
12. **未验证**：真实 HTTPS/nginx/LXC/多实例下的请求 ID 行为、多实例日志聚合、浏览器端 CORS 凭据+暴露头实测、生产 `APP_CORS_ALLOWED_ORIGINS`/`APP_VERSION` 实际取值。
13. **请求 ID 长度/字符限制**：>64 或含非 `[A-Za-z0-9._-]` 的客户端值会被替换为 UUID；若外部系统依赖特定格式（如带冒号/斜杠的 W3C traceparent），需先适配或在前端/网关侧转换。

## 8. 自动化验证

新增测试位于 `src/test/java/com/eval/gameeval/observability/`：

| 测试类 | 类型 | 用例数 | 覆盖内容 |
|---|---|---|---|
| `RequestIdFilterTest` | 单元（无 Spring） | 28 | 合法沿用、缺失/非法生成 UUID、字符集与 8/64 长度边界、响应头先于过滤链写入、异常路径 MDC 清理、仅移除自身 MDC key、`resolveRequestId` 契约 |
| `LogbackRequestIdPatternTest` | Spring Boot 上下文 | 3 | 活跃 CONSOLE pattern 含 `[%X{requestId:-}]` 且保留既有格式；根级别 INFO 与 `RECENT_WARN_ERROR` 保留；有/无 requestId 时的 pattern 渲染 |
| `RequestIdErrorHandlingTest` | 独立 MockMvc（真实 Filter + `GlobalExceptionHandler`） | 3 | 500 响应头与异常日志 MDC 一致、响应体保持 `code/message/data/retryable=false` 且不新增 `requestId` 字段；非法/缺失头时响应头与日志使用同一 UUID；控制器处理期间可读 MDC、结束后清理 |
| `RequestIdWebIntegrationTest` | Spring Boot + MockMvc + 隔离 MariaDB/Redis | 5 | 成功/400/401/403/404 响应头契约与响应体不变；`@LogRecord` 日志经 MDC 携带 requestId（沿用与生成两种场景）且不泄露 Access Token；CORS 预检允许与响应暴露 `X-Request-Id`、来源/凭据策略不变；监控诊断 UP 状态/脱敏/无口令；监控与 Actuator 四角色权限与 401/403 不泄露明细 |

复现命令（使用隔离测试库 `gameeval_w3_obs` 与 Redis DB 4；按本地环境替换）：

```bash
# 仅运行本次新增测试（实测：Tests run: 39, Failures: 0, Errors: 0, Skipped: 0；BUILD SUCCESS）
REPO_DIR=/root/gameeval-sys/.work/wt-backend-obs TEST_DB=gameeval_w3_obs REDIS_DB=4 \
  /root/gameeval-sys/.work/run-be-tests.sh test \
  -Dtest='RequestIdFilterTest,LogbackRequestIdPatternTest,RequestIdErrorHandlingTest,RequestIdWebIntegrationTest' \
  -DfailIfNoTests=false

# 全量构建 + 测试 + JaCoCo 行覆盖门禁（30%）
REPO_DIR=/root/gameeval-sys/.work/wt-backend-obs TEST_DB=gameeval_w3_obs REDIS_DB=4 \
  /root/gameeval-sys/.work/run-be-tests.sh clean verify
```

**全量验证（2026-12-23，worktree `.work/wt-backend-obs`，隔离库 `gameeval_w3_obs` + Redis DB 4）**：

- `clean verify` → `Tests run: 228, Failures: 0, Errors: 0, Skipped: 0`（基线 189 + 本次新增 39）；`All coverage checks have been met.`（JaCoCo 行覆盖门禁 30%）；`BUILD SUCCESS`（总耗时 1:20 min）。
- 日志：`/root/gameeval-sys/.work/w3-obs-verify.log`；测试环境要求同 [README.md](../../README.md) 测试章节与 `deploy/test/`。

手工冒烟（可选，需已启动后端与隔离依赖）：`curl -i -H 'X-Request-Id: manual-probe-0001' http://127.0.0.1:8080/auth/me` 应看到响应头 `X-Request-Id: manual-probe-0001`（401 场景亦然），并在后端日志中按 `[manual-probe-0001]` 检索到对应请求日志；本次未对运行中服务执行手工冒烟，自动化以 MockMvc + 真实隔离 MariaDB/Redis 覆盖。

## 9. 相关文档

- [ARCHITECTURE.md](../../ARCHITECTURE.md)：§4.1 通用请求链路、§4.6 监控与 SSE、§5 认证/权限、§11 文档索引
- [docs/security/rbac-matrix.md](../security/rbac-matrix.md)：监控/Actuator 权限矩阵（§5）、CORS 边界（§6.2）、接受风险与未验证项（§10–§11）
- [docs/operations/backup-restore.md](./backup-restore.md)：MariaDB/Redis 备份恢复与故障处理
- [docs/operations/database-migration.md](./database-migration.md)：Flyway 迁移、Schema 版本确认与失败恢复
- [deploy/README.md](../../deploy/README.md)、[deploy/docker-single/README.md](../../deploy/docker-single/README.md)、[deploy/lxc-multi-ct/README.md](../../deploy/lxc-multi-ct/README.md)：日志查看与部署诊断命令
- [README.md](../../README.md)：快速开始、鉴权、测试与文档索引
