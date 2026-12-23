# ADR-0001: 认证会话模型与统一响应契约

- **状态**：Accepted（2026-12-23；B05 #30 安全审计实现补充并入，变更明细见文末「修订记录」）
- **日期**：2026-12-23
- **决策者**：后端维护者（G01-B / #26 基线整理；B05 / #30 安全审计与实现补充）
- **关联**：Issue #26、#30；代码基线 `master`（2026-12-23，B05 合入后）
- **影响范围**：`security/`（含 `ClientIpResolver`）、`interceptor/`（含 `NotFoundExceptionAdvice`）、`aspect/`（`LogAspect`、`SensitiveDataMasker`）、`config/`（`SecurityConfig`、`CorsConfig`）、`exception/`（`GlobalExceptionHandler`、`BusinessException`、`ScoringConflictException`）、`controller/AuthController`、`service/impl/AuthServiceImpl`、`service/impl/UserServiceImpl`、前端请求/会话处理、部署配置（`AUTH_REFRESH_COOKIE_*`、`JWT_*`、`APP_CORS_ALLOWED_ORIGINS`、`APP_SECURITY_TRUSTED_PROXIES`）；完整审计见 [docs/security/rbac-matrix.md](../security/rbac-matrix.md)

## 背景（Context）

后端需要同时满足：

1. 前端（SPA）与后端跨域/经反向代理部署；SSE 监控流（EventSource）无法自定义 `Authorization` 请求头。
2. 登录态需要**可撤销**：登出、管理员踢指定会话/踢全部会话、禁用/删除用户、修改密码后，旧 Access Token 不应继续可用。
3. Refresh Token 不应暴露给 JavaScript，也不能被简单重放；并发刷新需要轮换。
4. 统一响应同时被前端、监控、可能的第三方调用方消费；HTTP 状态码与业务 `code` 必须可预期（安全层 401/403/404、校验错误 400、业务错误 200+code）。
5. 后端是多实例可扩展的单体；不能依赖进程内 HttpSession。

现状（源码实测，2026-12-23 B05 合入后）：

- `SecurityConfig`：`STATELESS`、CSRF 关闭、启用 `.cors(withDefaults())`；放行 `/auth/login`、`/auth/logout`、`/auth/refresh`；`/actuator/**`、`/admin/monitor/**`、`/admin/menus/**` 仅 `ROLE_super_admin`；`/users/**`、`/groups/**`、`/reviewer-groups/**`、`/statistics/**`、项目写/概览/统计导出与标准写接口等仅 `ROLE_admin`/`ROLE_super_admin`；`PUT /users/me/password` 对已认证用户开放；其余 `authenticated()`。
- `JwtTokenService`：HS256、`iss=jwt.issuer`、`sub=userId`、`jti`、`exp`，claims 含 `username`、`role`、`sid`、`type=access`、`tokenVersion`。
- `AuthSessionStore` / `RedisToken` / `TokenAuthenticationFilter`：Redis 存会话、用户会话集合、refresh 哈希、黑名单、tokenVersion、在线索引；`RedisToken.getUserIdByToken` 校验 JWT 与会话/版本/黑名单；`TokenAuthenticationFilter` 再按 `userId` 查询 DB `sys_user`，以 DB 用户启用/删除状态与 DB `role` 为准。
- `ClientIpResolver`：仅当 `remoteAddr` 属于可信代理（`app.security.trusted-proxies`，默认回环+私网）时才读取 `X-Forwarded-For`（从右向左跳过可信代理）或 `X-Real-IP`。
- `ResponseVO` / `GlobalExceptionHandler` / `BusinessException` / `ScoringConflictException` / `NotFoundExceptionAdvice` / `RestAuthenticationEntryPoint` / `RestAccessDeniedHandler` / `NotFoundFilter`：统一 JSON 结构，包含 `409 + retryable`、500 `retryable=false`、未知路由 404、`/actuator/**` 401。
- `LogAspect` + `SensitiveDataMasker`：`@LogRecord` 参数/返回值脱敏；`AuthController` 的 login/refresh/logout 不使用 `@LogRecord`。

## 决策（Decision）

### 1. Access Token：JWT（自包含声明）+ Redis 会话校验 + 每请求 DB 用户/角色校验

- 算法 HS256，密钥来自 `jwt.secret`（生产必须为 ≥32 字节强随机值）；签发者 `jwt.issuer`；默认有效期 `access-seconds=14400`（4 小时）。
- 请求通过 `Authorization: Bearer <token>` 传递；**唯一例外**：精确路径 `GET /admin/monitor/stream`（SSE）允许 `?accessToken=<token>` 回退（同时带 `Authorization` 头时优先头），其他接口不得接受查询参数令牌。
- JWT 仅承载身份声明与签名；**是否有效以 Redis 会话 + DB 用户状态为准**：`jti` 不在 `auth:blacklist:access:{jti}`、`sid` 对应 `auth:session:{sid}` 存在、`session.userId == sub`、Token 内 `tokenVersion == auth:user:tokenVersion:{userId}`；再查询 `sys_user`，不存在/停用/已删除不建立认证。**角色以 DB `sys_user.role` 为准**（JWT `role` 不作为授权依据）。
- `TokenAuthenticationFilter` 认证成功后将 principal 设为 `userId`（Long），authority 设为 `ROLE_<DB role>`；失败不抛异常，由安全层按路由输出 401/404；DB 校验异常记录日志并按未认证继续链。因此删除会话、拉黑 `jti`、递增 `tokenVersion`，或直接在 DB 停用/删除/改角色均可即时生效。

### 2. Refresh Token：不透明随机值 + HttpOnly Cookie + 严格单次轮换

- Refresh Token 为随机 UUID 字符串（去连字符），**不放入响应体**（`LoginResponseVO/RefreshResponseVO.refreshToken` 标注 `@JsonIgnore`）；登录/刷新时通过 `Set-Cookie` 写入 Refresh Cookie（`auth.refresh-cookie.*`：默认 `refreshToken`、`Path=/api/v1/auth/refresh`、`HttpOnly=true`、`Secure=true`、`SameSite=None`、`Max-Age=604800`）。登录失败不写 Cookie；刷新/登出失败清除 Cookie。
- Redis `auth:refresh:{sid}` 仅保存 Refresh Token 的 SHA-256 哈希与 `tokenId`，TTL 与 refresh 周期一致（默认 7 天）。
- 刷新请求（`POST /auth/refresh`）同时提交 body `sid` 与 Cookie；`AuthServiceImpl.refresh` 校验 `matchRefreshToken(sid, cookie)` → DB 用户存在/启用/未删除 → 以 DB 角色签发新 Access Token → 校验 `session.tokenVersion == 当前版本` → **轮换** Refresh Token（覆盖摘要）并**将旧 Access `jti` 写入黑名单**（TTL=旧 Token 剩余有效期），刷新会话 TTL/在线索引。`matchRefreshToken` 不匹配（含旧 refresh 重放）、DB 用户失效或 `tokenVersion` 不一致时撤销该 `sid` 会话并清理在线索引，返回 401（不泄露失败细节）。严格单次轮换无宽限期（多标签并发刷新需前端串行化，见 `docs/security/rbac-matrix.md` §10.1）。
- 每个用户默认最多 `max-sessions-per-user=10` 个会话；登录时按 `loginAt` 淘汰最旧会话。

### 3. 会话撤销

- 登出（`POST /auth/logout`，携带 `Authorization`）：删除 session/refresh、从用户会话集合移除、将当前 `jti` 写入黑名单（TTL=Access Token 剩余有效期）、重建在线索引并清理会话摘要缓存。
- 刷新轮换：签发新 Access/Refresh 时将旧 Access `jti` 拉黑；失败/重放撤销整个会话（见决策 2）。
- 管理员踢单会话/踢全部（`/admin/sessions/{sid}/kick`、`/admin/users/{userId}/kick-all`）：`AuthServiceImpl.kickSession/kickAllSessions` 校验管理员身份；`admin` **不可操作 `super_admin` 会话**（超级管理员会话受保护，`super_admin` 可操作）；删除对应会话与 refresh、**逐个会话拉黑 Access `jti`**、从用户会话集合移除并重建在线索引。`kickAllSessions` 不递增 `tokenVersion`（旧 Access 已按各会话拉黑、Refresh 已删除，且会话缺失会令令牌校验失败）。
- 用户禁用/删除/改密/角色变更等：`UserServiceImpl` 调用 `bumpTokenVersion(userId)` + `clearUserSessions(userId)`，确保旧 Token/Refresh 全部失效；`admin` 不可创建/修改/设为/删除 `super_admin`、不可删除其他 admin、不可踢 `super_admin` 会话。
- 会话/令牌相关键：`auth:session:*`、`auth:user:sessions:*`、`auth:refresh:*`、`auth:blacklist:access:*`（登出/踢下线/refresh 轮换旧 Access）、`auth:user:tokenVersion:*`、`auth:online:userIds`、`auth:online:summary:user:*`；路由缓存 `auth:menu:version`、`auth:routes:role:*`。TTL 与结构见 `ARCHITECTURE.md` §5/§6。

### 4. 统一响应与 HTTP 状态

- 成功/业务响应：HTTP 200 + `ResponseVO{code,message,data}`（`code=200/400/401/403/404/409/500`）。Service 返回/抛出的业务错误（`BusinessException` 或业务 `ResponseVO`）通常保持 HTTP 200，仅 body `code` 非 200；调用方必须同时判断 HTTP 状态与 `code`。
- 并发冲突（B02–B04）：评分提交/唯一键/锁冲突无法自动恢复时返回 **HTTP 200 + `code=409` + `retryable=true`**（`ScoringConflictException` 或 `GlobalExceptionHandler` 捕获 `ConcurrencyFailureException`/`QueryTimeoutException`/`DuplicateKeyException`）；评分提交为幂等 upsert，调用方可安全重试同一请求。未预期异常/非唯一约束的数据库错误为 **HTTP 500 + `code=500` + `retryable=false`**。
- 参数校验/绑定/缺参/JSON 解析错误：HTTP 400 + `{code:400,message,data:{code:"VALIDATION_ERROR"|...,errors:[{field,message}]}}`（`GlobalExceptionHandler`）。
- 安全层错误：HTTP 401（未认证/过期/无效令牌/DB 校验失败）、403（已认证但角色/归属不足）、404（未知路由）返回 `{code,message,data:null}`：未认证未知路由由 `RestAuthenticationEntryPoint` 返回 404，未认证访问 `/actuator/**` 视为受保护路由返回 401；已认证未知路由由 `NotFoundExceptionAdvice` 返回统一 404 `ResponseVO`（`X-Error-Written` 防重复写）；无权限由 `RestAccessDeniedHandler` 返回 403。CORS 预检在鉴权前处理（允许来源 200/不允许 403）。
- 登录失败统一 HTTP 200 + `code=401`“用户名或密码错误”、不写 Cookie；刷新失败 HTTP 200 + `code=401` 并清 Cookie。`/actuator/health` 成功时为 Actuator 原生 `{"status":"UP"}`（需 `super_admin`）。
- 成功响应统一使用 `ResponseVO.success(...)`；错误尽量使用工厂方法（含 `conflict`），禁止自定义不一致的 JSON 结构。

### 5. 授权边界

- 后端授权 = `SecurityConfig` 路径/角色规则 + Service 内资源归属/业务状态校验：`GET /projects/{id}` 要求管理员或已分配 `project_scorer`（非管理员对不存在项目同为 403）；评分用户须属于项目 `project_scorer` 且只能操作自己的评分；提交/成绩/历史/回调仅限本人提交（跨用户 404）；用户自助改密 `PUT /users/me/password` 对所有已认证角色开放；管理员防越权见决策 3。逐接口矩阵见 `docs/security/rbac-matrix.md` §3–§5。
- 前端动态路由/按钮权限仅用于 UX；**不得作为后端授权依据**。`/auth/me` 返回 `permissions`（`menu:<code>:view` 形式）供前端展示，服务端仍独立校验。
- 角色：`super_admin`、`admin`、`scorer`、`normal`。

## 备选方案与取舍（Alternatives）

| 方案 | 优点 | 缺点/风险 | 未采用原因 |
|---|---|---|---|
| A. JWT Access + Redis 会话/Refresh/黑名单/tokenVersion（已采用） | 可即时撤销；SSE 可回退查询参数；Refresh 不暴露给 JS 且可轮换；无需 HttpSession | Redis 成为认证强依赖；每请求需 Redis 校验；令牌/黑名单需 TTL 管理 | — |
| B. 纯无状态 JWT（无 Redis 会话） | 无需 Redis，水平扩展简单 | 无法即时撤销登出/踢下线/禁用；Refresh 撤销困难；需短 TTL+黑名单，仍要存储 | 无法满足会话撤销与在线用户管理需求 |
| C. 传统服务端 HttpSession | 实现简单、天然可撤销 | 多实例需粘性会话/共享 Session；SSE/CORS/Cookie 配置复杂；与前后端分离部署不符 | 与无状态 API 架构及多实例目标冲突 |
| D. 仅不透明 Token（Redis 查全部状态） | 无 JWT 密钥管理；易撤销 | 每次请求仍查 Redis；无法携带自包含声明；与 SSE/Gateway 调试生态弱相关 | JWT + 会话校验已满足需求，保留声明可读性 |
| E. Refresh Token 放响应体/localStorage | 实现简单 | XSS 可窃取 Refresh；不符合 HttpOnly Cookie 安全实践 | 安全风险不可接受 |
| F. 所有错误统一 HTTP 200 + `code` | 前端拦截器简单 | 代理/监控/网关无法区分认证/权限/校验错误；违反 HTTP 语义 | 采用 HTTP 状态与业务 code 并存，要求调用方同时判断 |

## 后果（Consequences）

- **正面**：登出/踢下线/禁用即时生效；Refresh 轮换与哈希存储降低重放风险；SSE 监控可通过 `accessToken` 回退；统一响应便于前端处理。
- **负面/代价**：
  - 认证强依赖 Redis：Redis 不可用或被清空时所有用户需重新登录；**Redis 不是业务数据权威来源**，丢失不影响 MariaDB 数据（见 `docs/operations/backup-restore.md`）。
  - 每个已认证请求至少做 Redis 会话/版本/黑名单校验；规模化时需关注 Redis 延迟与容量。
  - `accessToken` 查询参数可能出现在代理/访问日志与浏览器历史中；当前仅限 SSE 精确路径，应使用短有效期 Access Token、避免日志记录查询串，并持续评估是否改为一次性 SSE ticket（B05 接受风险，未改机制）。
  - CSRF 关闭依赖 Bearer 头 + HttpOnly Refresh Cookie + CORS 白名单 + `SameSite`/`Secure` 配置；纯 HTTP 或宽松 CORS 部署会削弱防护。
  - Refresh Cookie `Path` 默认按 `/api/v1/auth/refresh` 设计，与反向代理前缀绑定；后端根路径直连时需调整（见 `ARCHITECTURE.md` §5.3）。
  - 默认占位 `JWT_SECRET`、`FILE_RECEIPT_SECRET`（`change-me-*`）等仅用于本地；生产必须显式覆盖为强随机值（`FileReceiptVerifier` 启动校验 ≥32 字符），否则令牌/回执可被伪造。
  - 每请求增加一次 DB `sys_user` 查询（相比纯 Redis 校验有额外延迟/DB 依赖；换取 DB 停用/删除/改角色即时生效与角色权威）。
  - `X-Forwarded-For`/`X-Real-IP` 仅在直连 `remoteAddr` 属于 `app.security.trusted-proxies`（默认回环+私网）时读取；若后端被不可信内网客户端直达，默认私网信任过宽，应通过 `APP_SECURITY_TRUSTED_PROXIES` 收窄为反代地址。伪造头仅影响登录审计 IP/位置，不影响认证授权。
  - 登录/刷新未做暴力破解限流/锁定；严格单次 refresh 在并发/多标签未串行化时可能触发重登（前端以 `refreshPromise` 串行化）；`admin` 可查看/踢其他 admin 会话并重置非 super_admin 密码；CORS `*` 会退化为反射任意来源+凭据，生产禁止；`endProject`/状态纠偏 `end_date` 冲突、服务层直调残留、`submissions` 未限制仅 `normal` 等为已知问题（未修复，完整清单见 `docs/security/rbac-matrix.md` §10–§11）。
- **约束**：
  - 不得新增绕过 Redis 会话校验或 DB 用户/角色校验的 Token 验证路径；不得在非 `/admin/monitor/stream` 的 SSE 路径接受查询参数令牌。
  - 修改角色/令牌 claims/键结构时，必须同步 `JwtTokenService`、`RedisToken`、`AuthSessionStore`、`AuthServiceImpl`、`UserServiceImpl`、`TokenAuthenticationFilter`、`ClientIpResolver` 及相关测试（含 `auth/`、`integration/auth/` 四角色矩阵测试）。
  - 不得在日志/响应中输出密码、Token、Cookie、密钥；`@LogRecord` 不得标注在含敏感参数/返回值的方法上（登录/刷新/登出已移除）；`LogAspect` 必须经 `SensitiveDataMasker` 脱敏。
  - 新增接口默认需要认证；调整 `SecurityConfig` 放行/角色规则必须评审、补四角色矩阵测试并同步 `docs/security/rbac-matrix.md`。
  - 后端不得依赖前端权限判断；Service 必须做归属校验。
  - 前端/调用方必须同时处理 HTTP 状态与 `ResponseVO.code`；新增接口不得破坏既有响应契约。

## 验证与证据（Verification）

- 源码核对（2026-12-23，B05 合入后）：`SecurityConfig`、`CorsConfig`、`TokenAuthenticationFilter`、`NotFoundExceptionAdvice`、`NotFoundFilter`、`RestAuthenticationEntryPoint`、`RestAccessDeniedHandler`、`RedisToken`、`AuthSessionStore`、`JwtTokenService`、`ClientIpResolver`、`AuthController`、`AuthServiceImpl`、`UserServiceImpl`、`ResponseVO`、`GlobalExceptionHandler`、`BusinessException`、`ScoringConflictException`、`LogAspect`、`SensitiveDataMasker`。
- 自动化测试（2026-12-23）：全量 `clean verify` **189 tests 全绿**（B01 基线 57 + 评分 B02–B04 74 + 权限/会话审计 B05 58；`BUILD SUCCESS`、coverage checks met）；B05 新增 `auth/`（如 `AuthRbacMatrixIntegrationTest`、`AuthSessionRotationIntegrationTest`、`AuthCorsProxyAndLoggingIntegrationTest`、`ClientIpResolverTest`、`TokenAuthenticationFilterTest`、`SensitiveLogMaskingTest` 等）与 `integration/auth/`、`security/` 测试；测试映射与 F1–F14 修复证据见 `docs/security/rbac-matrix.md` §13。
- 备份/恢复演练（2026-12-23）：Redis 数据目录为空时新实例 `DBSIZE=0`，说明会话全部失效、用户需重新登录；MariaDB 数据不受影响（见 `docs/operations/backup-restore-drill-2026-12-23.md`）。
- 未验证/接受风险（本轮未确认或未修复）：真实 nginx/HTTPS/LXC 代理链与生产 `APP_CORS_ALLOWED_ORIGINS`/`AUTH_REFRESH_COOKIE_*`/`JWT_SECRET`/`FILE_RECEIPT_SECRET`/`APP_SECURITY_TRUSTED_PROXIES` 配置、SSE 查询参数令牌在访问日志中的暴露面、CSRF/CORS 残余风险、并发刷新/退出竞态的产品取舍、多实例限流与 JWT 密钥轮换流程、`endProject`/状态纠偏冲突等；完整清单见 `docs/security/rbac-matrix.md` §10–§11。

## 回滚与演进（Rollback / Evolution）

- 本决策为当前实现基线；若未来改为纯无状态 JWT 或引入网关级会话/短期 SSE ticket，应新增 ADR 并标注本 ADR 为 `Superseded`，不得直接改写结论。
- 回滚风险：修改令牌/会话键语义会导致现有登录态全部失效（用户需重新登录），需在发布说明中告知；旧版与新版并行部署时会话键不兼容，应避免滚动混跑或引入双写过渡。
- B05（#30）已对 RBAC 规则、会话刷新/撤销、代理信任、CORS 预检、错误契约与日志脱敏做出实现补充；本轮在同一决策框架内更新本 ADR 并追加「修订记录」，不新增 Superseded 条款。后续如改变决策方向（如改为纯无状态 JWT、SSE ticket、跨实例限流），须新增 ADR 将本 ADR 标注 `Superseded`，不得直接改写结论。

## 参考（References）

- `src/main/java/com/eval/gameeval/config/SecurityConfig.java`
- `src/main/java/com/eval/gameeval/interceptor/TokenAuthenticationFilter.java`、`RestAuthenticationEntryPoint.java`、`RestAccessDeniedHandler.java`、`NotFoundFilter.java`
- `src/main/java/com/eval/gameeval/security/AuthSessionStore.java`、`JwtTokenService.java`、`CurrentUserContext.java`
- `src/main/java/com/eval/gameeval/util/RedisToken.java`、`RedisKeyUtil.java`
- `src/main/java/com/eval/gameeval/controller/AuthController.java`、`AdminSessionController.java`
- `src/main/java/com/eval/gameeval/service/impl/AuthServiceImpl.java`、`UserServiceImpl.java`
- `src/main/java/com/eval/gameeval/models/VO/ResponseVO.java`、`exception/GlobalExceptionHandler.java`
- `ARCHITECTURE.md` §4、§5；`docs/operations/backup-restore.md`；`AGENTS.md` §4.4
- `src/main/java/com/eval/gameeval/security/ClientIpResolver.java`、`config/CorsConfig.java`、`interceptor/NotFoundExceptionAdvice.java`、`exception/BusinessException.java`、`exception/ScoringConflictException.java`、`aspect/SensitiveDataMasker.java`
- `docs/security/rbac-matrix.md`（B05 权限矩阵/会话安全审计）、`docs/operations/backup-restore.md`
- 相关 Issue：B05 #30、B01 #25、G01-B #26

## 修订记录

### 2026-12-23（B05 #30 合入，实现补充；未改变 ADR 决策方向）

- **Access Token 校验增强**：在 Redis 会话/版本/黑名单校验后增加每请求 DB `sys_user` 查询，用户须存在/启用/未删除，角色以 DB `role` 为准；JWT `role` 仅作签发声明。
- **Refresh 轮换强化**：刷新时校验 DB 用户状态/角色与会话 `tokenVersion`；轮换 Refresh（覆盖哈希）并拉黑旧 Access `jti`；旧 refresh 重放/不匹配撤销会话并清在线索引；严格单次轮换无宽限期；`refreshToken` 字段 `@JsonIgnore` 不进入响应体；登录失败不写 Cookie、刷新/登出失败清 Cookie。
- **会话撤销修正**：管理员踢单/踢全部逐个会话拉黑 Access `jti` 并清理（`kickAllSessions` **不**递增 `tokenVersion`；原文表述已修正）；`admin` 不可操作 `super_admin` 会话、不可创建/改/删/设 `super_admin`、不可删除其他 admin；禁用/删除/改密/角色变更走 `bumpTokenVersion` + `clearUserSessions`。
- **错误契约补充**：新增 `BusinessException` 统一业务错误；并发写入冲突 `HTTP 200 + code=409 + retryable=true`；未预期/数据访问错误 `HTTP 500 + code=500 + retryable=false`；已认证未知路由统一 404 `ResponseVO`（`NotFoundExceptionAdvice`），未认证未知路由 404、未认证 `/actuator/**` 401；CORS 预检在鉴权前处理。
- **代理信任边界**：登录 IP 改由 `ClientIpResolver` 解析，仅 `remoteAddr` 属于 `app.security.trusted-proxies`（默认回环+私网；`APP_SECURITY_TRUSTED_PROXIES`）时读取 XFF/`X-Real-IP`；两个 compose 与 `.env.example` 已透传；不再无条件信任代理头。
- **授权规则收紧**：`SecurityConfig` 按 `docs/security/rbac-matrix.md` 收紧（`/admin/menus/**` 等仅 super_admin；项目/用户/小组/统计/标准写接口仅 admin/super；`PUT /users/me/password` 例外）；`GET /projects/{id}` 归属校验；服务层残留与接受风险记录在 rbac-matrix §10–§11。
- **日志脱敏**：`LogAspect` 统一经 `SensitiveDataMasker` 脱敏；登录/刷新/登出移除 `@LogRecord`。
- **验证**：全量 `clean verify` 189 tests 全绿；B05 审计 58 tests；详见 `docs/security/rbac-matrix.md` §13。
