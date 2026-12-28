# 后端 RBAC 权限矩阵与会话安全审计（Issue #30 / B05）

> 适用仓库：GameEvalSys-Backend  
> 审计基线：`deba2f4`（B01 基线/夹具/脚本之上）  
> 实现位置：`src/main/java/com/eval/gameeval/{config,controller,interceptor,security,aspect,service}`  
> 自动化测试：`src/test/java/com/eval/gameeval/{security,auth,integration/auth}`  
> 角色：`super_admin`（超管）、`admin`（管理员）、`scorer`（评审/打分用户）、`normal`（普通用户）

## 0. 结论摘要

| 类别 | 数量/内容 |
| --- | --- |
| 已修复（经测试确认） | 14 项（F1–F14）：管理端接口越权收紧、项目详情归属、项目统计/导出越权、admin 创建 super_admin 提权、会话禁用/角色/tokenVersion、refresh 旧 token 轮换与重放清理、admin 踢 super_admin、CORS 预检、登录/用户管理日志泄露、未知路由 404 响应体不一致、代理 IP 伪造、Actuator 未认证状态码、测试 Redis DB 硬编码 |
| 已确认无问题 | 四角色 `/auth/**` 自助接口、`/projects/authorized` 与 `/projects/{id}/groups`、`/projects/{id}/records` 归属、提交记录数据隔离、401/403 安全层状态码、登录失败提示不可枚举、Cookie 属性与响应体不泄露 refreshToken、刷新令牌哈希存储 |
| 接受风险 / 设计取舍 | 严格单次 refresh 轮换（多标签并发刷新可能触发重登）、管理员可查看/踢其他管理员会话、admin 可重置非 super_admin 管理员密码、SSE 查询参数令牌、CORS 配置化、IP 审计可信范围（含反代下私网客户端被当作可信代理跳过）、认证阶段 DB 异常 fail-closed 返回 401（未改为 5xx）、JWT/文件回执默认占位密钥需部署覆盖、登录无限流 |
| 未验证 / 未修改（非本任务范围或需另开 issue） | `endProject` 结束后 `reconcileProjectStatuses` 可能按 `end_date` 回写状态、`MenuServiceImpl`/`ReviewerGroupServiceImpl` 服务层直调仍沿用旧角色判断（HTTP 层已收紧）、登录暴力破解限流、JWT 密钥轮换、生产部署实际 env 配置 |

> 全量测试结果：`Tests run: 115, Failures: 0, Errors: 0, Skipped: 0`（`BUILD SUCCESS`；隔离库 `gameeval_test_auth` + Redis DB 3）。
>
> 说明：前端动态路由只用于前端展示，**不作为后端授权依据**；下表的权限均由 `SecurityConfig`、服务层归属校验或资源查询条件保证。

## 1. 角色与菜单基线

| 角色 | 菜单基线（`sys_role_menu`，仅前端展示） | 后端核心能力 |
| --- | --- | --- |
| `super_admin` | 全部菜单（含 `super-admin` 目录、监控、菜单管理、AI 配置） | 所有管理端接口 + 菜单管理 + AI 运行配置 + 监控 + Actuator + 会话踢下线 |
| `admin` | 管理面板、项目管理、评审组、打分标准、用户管理、受审队伍、项目/平台统计、作业评分、首页 | 管理端业务接口（用户/项目/小组/评审组/标准/统计/导出）+ 在线用户与会话踢下线（不可踢 super_admin） |
| `scorer` | 首页、打分项目列表、项目打分、作业评分 | `/projects/authorized`、已分配项目的详情/小组/记录、标准详情、打分提交/查询、个人概览、个人会话；作业评分仅限被分配项目的提交 |
| `normal` | 首页、提交作业 | `/projects/authorized`、已分配项目的详情/小组/记录（首页调用）、提交相关（`/submissions/my*`）、标准详情、`/auth/me`、`/auth/routes`、`/users/me/password` |

## 2. 安全层规则与状态码约定

### 2.1 `SecurityConfig` 生效顺序（自上而下，先匹配先生效）

```text
permitAll:            POST /auth/login, /auth/logout, /auth/refresh
super_admin:          /actuator/**, /admin/monitor/**, /admin/menus/**, /admin/ai-settings**, /v3/api-docs/**, /swagger-ui/**（OPENAPI_ENABLED 控制）
admin | super_admin:  /admin/sessions, /admin/sessions/**, /admin/online-users, /admin/online-users/**,
                      /admin/users/**, /admin/**
authenticated:        PUT /users/me/password
admin | super_admin:  /users/**, /reviewer-groups/**, /groups/**, /statistics/**,
                      GET /scoring-standards/overview, POST /scoring-standards, PUT /scoring-standards/**,
                      GET /projects, GET /projects/overview, POST /projects, PUT /projects/**,
                      POST /projects/*/end, /projects/*/statistics/**, /projects/*/export/**
authenticated:        GET /submissions/my/score（先于教师规则，仅本人）
admin | super_admin | scorer:
                      /submissions/grading-list、/submissions/grading-stats、/submissions/*/ai-score、/submissions/*/ai-score/retry、
                      /submissions/*/score、/submissions/*/score/**、/submissions/*/return
                      （服务层复验项目归属；GET /submissions/{id} 也在服务层校验）
authenticated:        其余所有接口（含 /auth/me、/auth/routes、/auth/sessions/me、/projects/authorized、
                      /projects/{id}、/projects/{id}/groups、/projects/{id}/records、GET /scoring-standards**、
                      /scoring/**、其余 /submissions/**）
```

- `GET /projects/{id}` 不在安全层做角色限制，由 `ProjectServiceImpl.getProjectDetail` 做**归属校验**（管理员或已分配 `project_scorer`）。
- 所有 `OPTIONS` 预检由 Spring Security CORS 过滤器在鉴权前处理（复用 MVC `CorsConfig`），允许来源返回 200 / 不允许来源 403。
- `CSRF` 关闭：Bearer Token 放 `Authorization` 头，刷新凭证为 `HttpOnly` Cookie；详见第 6 节。

### 2.2 状态码约定（已测试）

| 场景 | HTTP 状态 | 响应体 | 处理位置 |
| --- | --- | --- | --- |
| 未认证访问需认证接口（含 `/admin/**`、`/actuator/**`、SSE） | 401 | `{"code":401,"message":"未登录或登录已过期","data":null}` | `RestAuthenticationEntryPoint` |
| 受保护接口在认证阶段加载用户时 DB 异常（`TokenAuthenticationFilter` 捕获，不建立认证） | 401 | 同未认证 401 结构 | `TokenAuthenticationFilter`（fail-closed）→ `RestAuthenticationEntryPoint`；见 §10 第 13 项 |
| 未认证访问未知路由 | 404 | `{"code":404,"message":"资源不存在","data":null}` | `RestAuthenticationEntryPoint`（路由存在性判断） |
| 已认证但角色不足（`SecurityConfig` 拒绝） | 403 | `{"code":403,"message":"权限不足，禁止访问","data":null}` | `RestAccessDeniedHandler` |
| 已认证访问未知路由 | 404 | `{"code":404,"message":"资源不存在","data":null}` | `NotFoundExceptionAdvice` + `NotFoundFilter` |
| 服务层归属/业务拒绝（如 scorer 访问未分配项目、非管理员调用服务层） | 200 | `{"code":403/404/401,...}` | 各 Service（沿用前端拦截器契约） |
| 登录失败（密码错误/用户不存在/已禁用） | 200 | `{"code":401,"message":"用户名或密码错误","data":null}`，无 `Set-Cookie` | `AuthServiceImpl.login` |
| 刷新失败（会话/令牌/用户失效） | 200 | `{"code":401,...}`，清除 refresh Cookie | `AuthServiceImpl.refresh` |
| 参数校验失败 | 400 | `{"code":400,"message":...,"data":{"errors":...}}` | `GlobalExceptionHandler` |
| 登出缺少 `Authorization` 头 | 400 | `{"code":400,...}`（`/auth/logout` 为 `permitAll`，前端始终带 token） | `GlobalExceptionHandler` |
| 未认证访问 `/actuator/**` | 401 | 同上 401 结构 | `RestAuthenticationEntryPoint`（Actuator 命名空间按受保护路由处理） |
| 无权限的 CORS 预检/实际请求 | 403 | 无 CORS 响应头 | Spring CORS |

> 注：`/actuator/health` 为 Actuator 原生响应（`{"status":"UP"}`），不包 `ResponseVO`；需要 `super_admin` 访问。

## 3. 接口权限矩阵

图例：✓ 允许；✗ 拒绝；◐ 仅本人/已分配资源；`SEC` = 安全层 HTTP 403；`SVC` = 服务层业务码（HTTP 200 + `code`）；`AUTH` = 任意已认证角色；`PUB` = 公开。

### 3.1 Auth（`/auth`）

| 接口 | super_admin | admin | scorer | normal | 规则/说明 |
| --- | --- | --- | --- | --- | --- |
| `POST /auth/login` | PUB | PUB | PUB | PUB | 成功 200 下发 access token + HttpOnly refresh Cookie；失败统一 401 业务码，不泄露账号是否存在 |
| `POST /auth/refresh` | PUB | PUB | PUB | PUB | `sid` + refresh Cookie；轮换 access/refresh，旧 access 立即拉黑、旧 refresh 失效；重放旧 refresh 撤销会话 |
| `POST /auth/logout` | AUTH | AUTH | AUTH | AUTH | 需 `Authorization`；撤销当前会话、拉黑 access、清 Cookie |
| `GET /auth/me` | ◐ | ◐ | ◐ | ◐ | 本人资料/角色/权限；响应不含密码、token |
| `GET /auth/routes` | ◐ | ◐ | ◐ | ◐ | 按当前角色返回菜单路由（数据库角色为准） |
| `GET /auth/sessions/me` | ◐ | ◐ | ◐ | ◐ | 本人会话列表（ip/device/location/时间），不含 token |

### 3.2 User（`/users`）

| 接口 | super_admin | admin | scorer | normal | 规则/说明 |
| --- | --- | --- | --- | --- | --- |
| `POST /users` | ✓ | ✓ | ✗ SEC | ✗ SEC | 角色白名单校验；**admin 不可创建 super_admin**；super_admin 可创建 super_admin |
| `PUT /users/{id}` | ✓ | ✓ | ✗ SEC | ✗ SEC | admin 不可修改/设置 super_admin；不可改自己角色；改角色/状态/密码会撤销目标用户会话并递增 tokenVersion |
| `PUT /users/batch-status` | ✓ | ✓ | ✗ SEC | ✗ SEC | admin 批量禁用时跳过 super_admin；禁用成功会撤销会话 |
| `DELETE /users/{id}` | ✓ | ✓ | ✗ SEC | ✗ SEC | admin 不可删 super_admin/其他 admin；不可删自己；删除即撤销会话 |
| `DELETE /users/batch-delete` | ✓ | ✓ | ✗ SEC | ✗ SEC | 禁止删除 super_admin；admin 不可删其他 admin/自己 |
| `PUT /users/me/password` | ✓ | ✓ | ✓ | ✓ | 任意已认证角色可改自己密码；成功后撤销本人全部会话（需重新登录） |
| `GET /users` | ✓ | ✓ | ✗ SEC | ✗ SEC | 用户分页列表（不含密码） |
| `GET /users/overview` | ✓ | ✓ | ✗ SEC | ✗ SEC | 用户概览 |
| `POST /users/batch-query` | ✓ | ✓ | ✗ SEC | ✗ SEC | 仅返回 `UserDetailVO`（无密码） |

### 3.3 Project（`/projects`）

| 接口 | super_admin | admin | scorer | normal | 规则/说明 |
| --- | --- | --- | --- | --- | --- |
| `GET /projects` | ✓ | ✓ | ✗ SEC | ✗ SEC | 全量项目列表仅管理端；普通/scorer 走 `/projects/authorized` |
| `GET /projects/overview` | ✓ | ✓ | ✗ SEC | ✗ SEC | 管理端项目概览 |
| `POST /projects` | ✓ | ✓ | ✗ SEC | ✗ SEC | 创建项目（校验标准/小组/评审组/评分人角色） |
| `PUT /projects/{id}` | ✓ | ✓ | ✗ SEC | ✗ SEC | 编辑项目 |
| `POST /projects/{id}/end` | ✓ | ✓ | ✗ SEC | ✗ SEC | 结束项目 |
| `GET /projects/{id}` | ✓ | ✓ | ◐ | ✗ SVC | 管理员任意项目；scorer 仅 `project_scorer` 已分配项目；其他 403（不存在的项目对非管理员也返回 403，避免存在性探测） |
| `GET /projects/authorized` | ◐ | ◐ | ◐ | ◐ | 按 `project_scorer` 返回当前用户被分配项目（admin/normal 无分配时为 0 条） |
| `GET /projects/{id}/peer-roster`、`PUT /projects/{id}/peer-roster` | ✓ | ✓ | ✗ SEC | ✗ SEC | 服务层复验管理员。整单保存，名单版本冲突或已有评分拒绝修改 |
| `GET /projects/{id}/groups` | ✓ | ✓ | ◐ | ◐ | 管理页指定 `management=true`，仅管理员读取全部组。默认按本人可评范围返回，未分配的管理员可查看全部组 |
| `GET /projects/{id}/records` | ✗ SVC | ✗ SVC | ◐ | ✗ SVC | 当前用户在该项目的打分记录；非管理员未分配返回 SVC 403；管理员不自动放行（按“我的记录”语义） |
| `GET /projects/{id}/statistics` | ✓ | ✓ | ✗ SEC | ✗ SEC | 项目统计仅管理端 |
| `GET /projects/{id}/statistics/groups/{gid}` | ✓ | ✓ | ✗ SEC | ✗ SEC | 分组指标统计仅管理端 |
| `GET /projects/{id}/export` | ✓ | ✓ | ✗ SEC | ✗ SEC | 导出项目评分 Excel 仅管理端 |
| `GET /projects/{id}/export/group-indicator-items` | ✓ | ✓ | ✗ SEC | ✗ SEC | 导出小组评分汇总仅管理端 |
| `GET /projects/{id}/export/abnormal-scores` | ✓ | ✓ | ✗ SEC | ✗ SEC | 导出异常评分仅管理端 |

### 3.4 Group / Reviewer Group（`/groups`、`/reviewer-groups`）

| 接口 | super_admin | admin | scorer | normal | 规则/说明 |
| --- | --- | --- | --- | --- | --- |
| `GET /groups`、`GET /groups/overview` | ✓ | ✓ | ✗ SEC | ✗ SEC | 小组管理列表/概览仅管理端；scorer 打分页使用 `/projects/{id}/groups` |
| `POST /groups`、`POST /groups/batch-create`、`PUT /groups/{id}`、`POST /groups/{id}/add-to-project` | ✓ | ✓ | ✗ SEC | ✗ SEC | 小组写操作仅管理端（服务层亦有 admin 校验） |
| `GET /reviewer-groups`、`GET /reviewer-groups/{id}`、`GET /reviewer-groups/overview` | ✓ | ✓ | ✗ SEC | ✗ SEC | 修复前 list/detail 无角色校验；现安全层收紧为管理端 |
| `POST /reviewer-groups`、`PUT /reviewer-groups/{id}` | ✓ | ✓ | ✗ SEC | ✗ SEC | 服务层另有 admin/创建者校验 |

### 3.5 Scoring Standard（`/scoring-standards`）

| 接口 | super_admin | admin | scorer | normal | 规则/说明 |
| --- | --- | --- | --- | --- | --- |
| `GET /scoring-standards`、`GET /scoring-standards/{id}` | ✓ | ✓ | ✓ | ✓ | 读取对已认证角色开放（scorer 打分表单需要标准详情；标准为只读配置数据） |
| `GET /scoring-standards/overview` | ✓ | ✓ | ✗ SEC | ✗ SEC | 概览仅管理端 |
| `POST /scoring-standards`、`PUT /scoring-standards/{id}` | ✓ | ✓ | ✗ SEC | ✗ SEC | 写操作仅管理端（服务层亦有 `isAdmin` 校验） |

### 3.6 Scoring Record（`/scoring/records`、`/scoring/overview`）

| 接口 | super_admin | admin | scorer | normal | 规则/说明 |
| --- | --- | --- | --- | --- | --- |
| `POST /scoring/records` | ◐ | ◐ | ◐ | ✗ SVC | 仅 `project_scorer` 已分配用户可提交（实际业务为 scorer；未分配的管理员同样 SVC 403）；未认证 401 |
| `GET /scoring/records` | ◐ | ◐ | ◐ | ◐ | 仅返回当前用户自己的记录；查他人/未打分返回 SVC 404，不泄露他人数据 |
| `GET /scoring/overview` | ◐ | ◐ | ◐ | ◐ | 个人打分概览（按当前用户） |

### 3.7 Statistics（`/statistics`）

| 接口 | super_admin | admin | scorer | normal | 规则/说明 |
| --- | --- | --- | --- | --- | --- |
| `GET /statistics/platform` | ✓ | ✓ | ✗ SEC | ✗ SEC | 平台统计仅管理端（修复前依赖服务层业务码） |

### 3.8 Submission（`/submissions`）

| 接口 | super_admin | admin | scorer | normal | 规则/说明 |
| --- | --- | --- | --- | --- | --- |
| `GET /submissions/my/projects` | ◐ | ◐ | ◐ | ◐ | 所有启用提交的项目（只读） |
| `GET /submissions/my`、`GET /submissions/my/history` | ◐ | ◐ | ◐ | ◐ | 仅当前用户自己的提交记录 |
| `GET /submissions/my/score` | ◐ | ◐ | ◐ | ◐ | 仅当前用户自己的提交；他人 submissionId 返回 404 |
| `POST /submissions`、`POST /submissions/callback` | ✓ | ✓ | ✓ | ✓ | 服务层强制 `userId = 当前用户`，不可代他人提交；正式提交的文件回执经 `FileReceiptVerifier` 校验。旧回调只确认本人已签收的同一文件，不能新增或替换附件。开启 AI 评分的项目提交成功后由事务提交后登记后台任务（不在请求线程调用模型） |
| `GET /submissions/grading-list`、`GET /submissions/grading-stats` | ✓ | ✓ | ◐ | ✗ SEC | 教师工作台列表/统计；`scorer` 仅能查询 `project_scorer` 分配给自己的项目，项目归属在服务层校验 |
| `GET /submissions/{submissionId}` | ✓ | ✓ | ◐ | ✗ SEC | 评分详情；`scorer` 仅限分配项目，越权返回业务 403/404 |
| `GET /submissions/{submissionId}/files/{fileType}` | ✓ | ✓ | ◐ | ◐ | `project` 为项目文件，`ppt` 为答辩材料。管理员和评分员遵循评分详情权限，普通用户仅限本人。未认证返回 HTTP 401。越权、附件缺失或完整性校验失败统一返回 HTTP 404。 |
| `GET /submissions/{submissionId}/ai-score` | ✓ | ✓ | ◐ | ✗ SEC | 只返回当前提交版本且 `READY` 的 AI 参考分；排队/生成中/失败返回对应状态，不触发模型 |
| `POST /submissions/{submissionId}/ai-score/retry` | ✓ | ✓ | ◐ | ✗ SEC | 评分员仅限分配项目。锁定当前提交并复核失败任务编号、版本和重试资格，拒绝用量未知、已撤权或过期任务。重新入队不改变教师评分 |
| `POST /submissions/{submissionId}/score` | ✓ | ✓ | ◐ | ✗ SEC | 保存教师评分草稿，不改变最终成绩；已评分提交拒绝草稿修改 |
| `PUT /submissions/{submissionId}/score/finalize` | ✓ | ✓ | ◐ | ✗ SEC | 教师确认最终评分，写入 `submission_record` 后才对学生可见 |
| `POST /submissions/{submissionId}/return` | ✓ | ✓ | ◐ | ✗ SEC | 打回并清除最终分和最终标记 |

> 说明：提交相关学生接口当前未按角色额外限制（评审/管理员也可作为提交人），属既有行为；数据归属由 `userId` 强制保证。是否限制仅 `normal` 提交需产品确认，未在本次变更。教师评分接口已在 `SecurityConfig` 限制为 `admin/super_admin/scorer`，项目归属由服务层复验；学生 `GET /submissions/my/score` 只返回教师确认后的最终成绩。AI 参考分 `is_final` 恒为 0。

### 3.9 Admin Session / Online Users（`/admin`）

| 接口 | super_admin | admin | scorer | normal | 规则/说明 |
| --- | --- | --- | --- | --- | --- |
| `GET /admin/online-users`、`GET /admin/online-users/overview` | ✓ | ✓ | ✗ SEC | ✗ SEC | 在线用户列表/概览（含 IP/设备/位置） |
| `GET /admin/sessions?userId=` | ✓ | ✓ | ✗ SEC | ✗ SEC | 查看目标用户会话（含 sid/ip/device），**仅查看**不做破坏操作 |
| `POST /admin/sessions/{sid}/kick` | ✓ | ✓ | ✗ SEC | ✗ SEC | 踢指定会话；**admin 不可踢 super_admin 会话**（SVC 403） |
| `POST /admin/users/{userId}/kick-all` | ✓ | ✓ | ✗ SEC | ✗ SEC | 踢目标用户全部会话；**admin 不可踢 super_admin**（SVC 403） |

### 3.10 Monitor / Menu / Actuator

| 接口 | super_admin | admin | scorer | normal | 规则/说明 |
| --- | --- | --- | --- | --- | --- |
| `GET /admin/monitor/**`（含 SSE `/stream`） | ✓ | ✗ SEC | ✗ SEC | ✗ SEC | 服务器监控仅 super_admin；SSE 允许 `accessToken` 查询参数回退（仅精确路径 `/admin/monitor/stream`，仍受 super_admin 约束） |
| `GET/POST/PUT/DELETE /admin/menus/**` | ✓ | ✗ SEC | ✗ SEC | ✗ SEC | 修复前 admin 可访问 `/admin/menus`；现仅 super_admin（与菜单管理功能定位一致） |
| `GET /admin/ai-settings` | ✓ | ✗ SEC | ✗ SEC | ✗ SEC | 仅 super_admin；返回脱敏 AI 运行配置、来源、修订号与运行时就绪状态，**不返回 API Key 明文/密文** |
| `PUT /admin/ai-settings` | ✓ | ✗ SEC | ✗ SEC | ✗ SEC | 仅 super_admin；保存后写 `ai_settings` 并实时应用/多实例约 5 秒同步。API Key 可写不可读，AES-GCM 加密落库；审计切面关闭请求/响应体记录。校验失败返回业务码 400/HTTP 400，不落库 |
| `/actuator/**` | ✓ | ✗ SEC | ✗ SEC | ✗ SEC | 未认证 401；默认仅 health 暴露；无公开 `/health` 端点（健康检查走 `/admin/monitor/health`，super_admin） |
| `/v3/api-docs`、`/v3/api-docs/**`、`/v3/api-docs.yaml`、`/swagger-ui.html`、`/swagger-ui/**`（F07-B） | ✓ | ✗ SEC | ✗ SEC | ✗ SEC | 仅 `super_admin`；`OPENAPI_ENABLED=false` 时全部 404（`OpenApiContractTest`/`OpenApiDisabledTest`）；未认证 `/swagger-ui/index.html` 为 404（既有未知路由语义，不泄露内容） |

## 4. 资源归属与数据隔离

| 资源 | 校验点 | 规则 | 测试 |
| --- | --- | --- | --- |
| 项目详情 | `ProjectServiceImpl.getProjectDetail` | 管理员任意；其他角色必须是 `project_scorer` 记录；先校验归属再做缓存/存在性判断，非管理员对不存在项目同样 403 | `AuthRbacMatrixIntegrationTest#projectDetailOwnershipIsScopedToAssignedScorerOrAdmin` |
| 互评范围 | `ScoringScope`、`PeerRosterServiceImpl` | 普通项目照旧。启用互评后，评分人须有有效分配，分组者排除本组，仅评审者含所有组。详情、任务、历史、概览、提交和改分按本人范围校验。管理员对项目的管理权不授予代评权 | `PeerScoringIntegrationTest`、`PeerRosterWebIntegrationTest`、`PeerRosterTransactionIntegrationTest` |
| 项目小组 | `GroupServiceImpl.getProjectGroups` | 管理员任意；其他角色需 `project_scorer` | `#projectScopedEndpointsRespectAssignment` |
| 项目打分记录 | `ScoringRecordServiceImpl.getUserProjectRecords` / `submitScore` | 已分配 scorer 且只能读写自己的记录 | `#projectScopedEndpointsRespectAssignment`、`#scoringRecordPermissionsAndOwnership` |
| 授权项目列表 | `ProjectServiceImpl.getAuthorizedProjects` | 仅返回当前用户 `project_scorer` 项目 | `#projectScopedEndpointsRespectAssignment` |
| 用户数据 | `UserServiceImpl` | 管理端接口仅 admin/super；`/users/me/password` 仅改自己 | `#userManagementIsAdminOnlyAndSelfPasswordIsOpenToAllRoles` |
| 附件下载 | `SubmissionServiceImpl`、`SubmissionStorage` | 以服务端记录选择附件，限定上传目录，拒绝软链并校验长度和 SHA-256 | `SubmissionDownloadIntegrationTest` |
| 提交记录 | `SubmissionServiceImpl` | 查询/评分结果强制 `userId = 当前用户`；跨用户 404 | `#submissionEndpointsAreScopedToCurrentUser` |
| 评分标准 | 读取对已认证角色开放、写仅管理端 | 标准为全局只读配置；不影响个人数据 | `#groupReviewerGroupAndStandardPermissions` |
| 当前用户身份/角色 | `TokenAuthenticationFilter` | 每次请求以 DB `sys_user.is_enabled/is_deleted/role` 为准；停用/删除立即失效；角色变更立即生效 | `TokenAuthenticationFilterTest`、`AuthSessionRotationIntegrationTest#databaseDisableTakesEffectImmediately`、`#databaseRoleChangeIsAuthoritative` |

## 5. 会话与令牌安全

### 5.1 令牌模型
- Access Token：JWT（HS256，4h），claims 含 `sub`、`role`、`sid`、`type=access`、`tokenVersion`、`jti`、`username`。
- Refresh Token：随机 UUID（hex），**仅通过 `HttpOnly` Cookie 下发**，服务端只存 SHA-256 摘要（`AuthSessionStore.saveRefresh`），响应体不返回（`LoginResponseVO.refreshToken` 标注 `@JsonIgnore`）。
- 会话：Redis Hash `auth:session:{sid}`；用户会话索引 `auth:user:sessions:{userId}`；token 黑名单 `auth:blacklist:access:{jti}`；token 版本 `auth:user:tokenVersion:{userId}`。

### 5.2 已验证行为
| 行为 | 结果 | 证据 |
| --- | --- | --- |
| 登录成功 | 下发 access token + HttpOnly/Secure/SameSite=None/Path=/api/v1/auth/refresh Cookie；响应体无 refreshToken/密码 | `AuthSessionRotationIntegrationTest#loginCookieAttributesAndResponseRedaction` |
| 登录失败（密码错/不存在/禁用） | 相同 `401 用户名或密码错误`，不下发 Cookie | `#failedLoginIsIndistinguishableAndSetsNoCookie` |
| 刷新轮换 | 新 access/refresh 生效；旧 access 立即拉黑失效；旧 refresh 重放被拒并撤销会话（新 token 亦失效） | `#refreshRotatesTokensAndOldTokensAreInvalidated` |
| 刷新参数缺失/错误 | 缺 Cookie 业务 400；缺 sid 参数 400；错误 sid 401 且不影响原会话 | `#refreshValidationAndWrongCookie` |
| 管理员禁用用户 | 旧 access 401、refresh 401、无法登录；管理员自身会话不受影响 | `#adminDisableRevokesSessionsAndBlocksRefreshAndLogin` |
| DB 直接停用（绕过撤销逻辑） | 每请求 DB 校验使旧 access 立即失效；refresh 拒绝并清理会话；恢复启用后旧会话不可复活 | `#databaseDisableTakesEffectImmediately` |
| 管理员改角色 | 撤销旧会话；重新登录后按新角色授权 | `#adminRoleChangeRevokesSessionsAndNewRoleApplies` |
| DB 直接改角色 | 旧 token 权限按 DB 新角色立即收敛/提升（不以 JWT 声明为准） | `#databaseRoleChangeIsAuthoritative` |
| tokenVersion 变更 | 旧 access 失效；旧会话 refresh 也被拒并清理 | `#tokenVersionChangeInvalidatesSessionAndRefresh` |
| 登出 | 撤销当前会话与 access、清 refresh Cookie；旧 token/refresh 均失效 | `#logoutRevokesSessionAndClearsCookie` |
| 管理员踢单会话/全端 | 目标会话失效；其他会话不受影响；目标 user 会话清空 | `#adminKickSessionAndKickAll` |
| 管理员越权踢 super_admin | 被拒（SVC 403），super_admin 会话保持 | `#adminCannotKickSuperAdminSession` |
| SSE 查询参数令牌范围 | 仅精确 `/admin/monitor/stream` 生效；其他路径忽略；带 Authorization 头时优先头 | `TokenAuthenticationFilterTest`、`AuthRbacMatrixIntegrationTest#queryParamTokenFallbackOnlyForSse` |

### 5.3 设计说明
- **tokenVersion**：角色/状态/密码变更时 `revokeUserSessions` 递增版本并清理会话；access 校验比较 JWT 中版本与 Redis 当前版本；refresh 校验会话保存的版本与当前版本，版本不一致即拒绝并清理（避免仅靠外部 bump 后 refresh 续期）。
- **旧 access 立即失效**：refresh 成功时对旧 `accessJti` 写入黑名单（TTL=旧 token 剩余有效期），再写入新 `jti`。
- **严格单次 refresh**：refresh 摘要被新 token 覆盖；任何旧 refresh 重放都会判定为不匹配并撤销会话（reuse detection）。多标签页/并发刷新若未串行化可能触发重登，前端 `request.js` 已用 `refreshPromise` 串行化同页刷新；见第 10 节接受风险。
- **登出**：`RedisToken.deleteToken` 删除会话/刷新摘要/用户索引，并拉黑当前 access 的 `jti`。

## 6. Cookie / CORS / CSRF / 代理信任边界

### 6.1 Refresh Cookie 属性（`AuthController`）
| 属性 | 默认值 | 说明 |
| --- | --- | --- |
| Name | `refreshToken` | 可通过 `AUTH_REFRESH_COOKIE_NAME` 覆盖 |
| HttpOnly | `true` | JS 不可读；refresh token 不出现在响应体/localStorage |
| Secure | `true` | 仅 HTTPS 发送；本地 HTTP 调试需显式关闭或使用 HTTPS 反代 |
| SameSite | `None` | 跨站前端 + 反代场景；需配合 Secure；同源部署可改为 `Lax` 以进一步降低 CSRF 面 |
| Path | `/api/v1/auth/refresh` | 匹配前端/nginx `api/v1` 去前缀拓扑（`rewrite ^/api/v1/(.*)$ /$1`）；若直连后端无 `/api/v1` 前缀，需用 `AUTH_REFRESH_COOKIE_PATH=/auth/refresh` 覆盖 |
| Max-Age | 604800（7 天） | 与 `jwt.refresh-seconds` 一致 |

- 登录/刷新响应设置 Cookie；刷新失败与登出返回 `Max-Age=0` 清除 Cookie。
- 响应体与日志不含 refreshToken（仅服务端用于写 Cookie）。
- 登录响应含 access token（前端需要），已由 Spring Security 默认 `Cache-Control: no-store` 保护。

### 6.2 CORS
- `CorsConfig` 通过 `app.cors.allowed-origins`（env `APP_CORS_ALLOWED_ORIGINS`）配置允许来源；`allowCredentials=true`；允许方法 `GET/POST/PUT/DELETE/OPTIONS`；允许头 `*`；预检缓存 3600s。
- 修复前 `SecurityConfig` 未启用 `.cors()`，受保护接口的预检会被 401；现已启用 `.cors(withDefaults())`，复用 MVC CORS 配置（`CorsConfig` 为 `WebMvcConfigurer`，Spring Security 通过 `HandlerMappingIntrospector` 读取 MVC 配置；不是独立 `CorsConfigurationSource` bean，已由预检测试验证）。
- 允许来源显式白名单；仅当 `app.cors.allowed-origins=*` 时退化为 `allowedOriginPatterns("*")` + 凭据（**不推荐**，会反射任意来源）。
- 默认来源：`http://localhost:5173,http://localhost,http://192.168.1.151:8999,http://192.168.1.151:8899,http://192.168.175.1:5173`（线上需通过 `APP_CORS_ALLOWED_ORIGINS` 配置实际前端域名）。

### 6.3 CSRF
- `csrf.disable()`：API 认证使用 `Authorization: Bearer`，不依赖 Cookie 会话；唯一使用 Cookie 的 `/auth/refresh` 需要 `sid` + refresh Cookie 双重条件，且 CORS 限制可读取响应的来源。
- 残余风险：若允许来源被攻破或配置过宽（如 `*`），或存在 XSS，则 cookie/令牌仍可能被利用；因此保持来源白名单、HttpOnly、SameSite 与 CSP/XSS 防护。

### 6.4 代理信任边界（`ClientIpResolver`）
- 配置：`app.security.trusted-proxies`，逗号分隔 IP/CIDR；默认 `127.0.0.0/8,::1/128,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16`（回环 + 私有网段，适配 Docker/LXC nginx 拓扑）。
- 解析算法：
  1. `remoteAddr` 不在可信代理列表 → **忽略** `X-Forwarded-For`/`X-Real-IP`，直接使用 `remoteAddr`；
  2. remote 可信 → 解析 `X-Forwarded-For` 链，**从右向左**跳过可信代理，返回第一个非可信地址（nginx `$proxy_add_x_forwarded_for` 把真实客户端追加在右侧，客户端伪造的左侧值被忽略）；
  3. 无 XFF 时回退 `X-Real-IP`；非法/`unknown`/带端口/方括号 IPv6 规范化处理，绝不对非法字符串做 DNS 解析；
  4. 整条链均为可信代理时取最左端。
- **反代场景残余风险**：默认信任全部私网段；若真实客户端本身位于私网（如办公网/VPN 用户），其地址在 XFF 从右向左扫描时会被当作可信代理跳过，最终可能取到最左端（客户端可伪造）的值，导致审计 IP/位置不准确。该风险**仅影响登录审计 IP/位置，不影响认证与授权**；需要精确审计时，应将 `app.security.trusted-proxies` 收窄为仅实际 nginx 地址/网段，不要包含客户端所在私网段。
- 生产建议：若后端可能被不可信内网客户端直达，将 `app.security.trusted-proxies` 收窄为仅 nginx 地址（如 `10.0.0.5/32` 或 `172.18.0.0/16`）。
- nginx 侧保持 `proxy_set_header X-Real-IP $remote_addr;` 与 `proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;` 即可；无需前端改动。

## 7. 敏感信息与日志

### 7.1 响应
- 登录响应：`token`（access token，前端需要）+ `sid` + `expireTime` + `userInfo`；**不含** `refreshToken`（`@JsonIgnore`）、密码哈希、Cookie 值。
- `/auth/me`、`/auth/routes`、`/auth/sessions/me`、`/users`、`/users/batch-query` 不含密码/token/refresh。
- 登录失败/刷新失败/登出失败为通用提示，不区分用户是否存在、密码/令牌哪一步失败。
- 错误信息可能包含 `e.getMessage()`（既有实现），本次未发现其泄露密码/token 的路径；数据库异常文本可能出现在服务层 500 消息中（既有行为，未改动）。

### 7.2 日志
- **已修复**：`AuthController` 的 `login`/`logout`/`refresh` 移除 `@LogRecord`，避免 `LogAspect` 以 INFO 打印入参（明文密码）与返回值（access/refresh token、Set-Cookie）。
- `LogAspect` 对所有 `@LogRecord` 方法的参数与返回值统一经 `SensitiveDataMasker` 脱敏：
  - 敏感字段（大小写/下划线/连字符归一化）：`password`、`passwd`、`pwd`、`newPassword`、`oldPassword`、`confirmPassword`、`token`、`accessToken`、`refreshToken`、`idToken`、`authorization`、`cookie`、`setCookie`、`secret`、`secretKey`、`jwtSecret`、`fileReceiptSecret`、`credential(s)`、`apiKey`、`privateKey` → `***`；
  - 嵌套对象/集合/数组递归处理；`ResponseEntity` 的 `Set-Cookie` 头同样脱敏；
  - 序列化失败时回退字符串正则脱敏（`password=...`/`"refreshToken":"..."`/`Bearer xxx` 等）。
- 审计日志行为保留（仍记录模块/操作/方法/耗时/脱敏后的参数与返回值）；异常日志记录异常信息与堆栈。
- `AuthServiceImpl` 登录/登出成功日志仅含 userId/username；错误日志不含密码或 token。
- 测试：`SensitiveLogMaskingTest`（单元）与 `AuthCorsProxyAndLoggingIntegrationTest#sensitiveCredentialsAndTokensAreNotLogged`（端到端捕获日志，覆盖登录、自助改密、创建用户、管理员重置密码、刷新）。测试环境 MyBatis SQL 日志走 stdout（`application-test.yml` 的 `StdOutImpl`），未被 SLF4J 捕获，但生产日志级别/实现不启用 SQL 参数明文输出时无此风险；建议生产保持 `com.eval.gameeval` 非 DEBUG 或确认 MyBatis 日志不落盘（既有配置，未改）。

## 8. 已修复问题（经测试确认）

| # | 问题 | 修复位置 | 验证测试 |
| --- | --- | --- | --- |
| F1 | `GET /projects` 全量项目列表任意登录用户可读 | `SecurityConfig`（GET `/projects`、`/projects/overview` 仅 admin/super） | `AuthRbacMatrixIntegrationTest#projectManagementEndpointsAreAdminOnly` |
| F2 | `GET /projects/{id}` 任意登录用户可读任意项目（含未分配 scorer/normal） | `ProjectServiceImpl.getProjectDetail` 归属校验（管理员或 `project_scorer`，先校验再缓存/存在性判断） | `#projectDetailOwnershipIsScopedToAssignedScorerOrAdmin` |
| F3 | `/projects/{id}/statistics/**`、`/projects/{id}/export/**` 任意登录用户可读统计/导出全量评分数据 | `SecurityConfig` 仅 admin/super | `#projectStatisticsAndExportsAreAdminOnly` |
| F4 | `/reviewer-groups/**`（list/detail 无角色校验）、`/groups/**`、`/users/**`（除自助改密）、`/statistics/**`、标准写接口/概览 管理端接口未按角色收紧 | `SecurityConfig` admin/super（`PUT /users/me/password` 保持全角色） | 矩阵测试各角色断言 |
| F5 | `admin` 可通过 `POST /users` 创建 `role=super_admin` 账号提权（并可登录获得 super_admin 权限） | `UserServiceImpl.createUsers` 角色白名单 + `admin` 不可创建 super_admin；`UserCreateDTO.UserDTO.role` 增加 `@Pattern` | `#adminCannotCreateSuperAdminButSuperAdminCan` |
| F6 | `admin` 可修改 `/admin/menus/**`（菜单管理仅 super_admin 定位） | `SecurityConfig` `/admin/menus/**` 仅 super_admin | `#adminSessionMonitorMenuAndActuatorPermissions` |
| F7 | `@LogRecord` 将登录密码、access/refresh token、Cookie 以及创建/改密 DTO 密码写入 INFO 日志 | `AuthController` 移除敏感方法 `@LogRecord`；`LogAspect` + `SensitiveDataMasker` 脱敏；`UserController` 经脱敏后仍保留审计日志 | `SensitiveLogMaskingTest`、`#sensitiveCredentialsAndTokensAreNotLogged` |
| F8 | 代理头无条件信任且取 XFF 最左值，客户端可伪造登录 IP/位置 | 新增 `ClientIpResolver`（`app.security.trusted-proxies`、XFF 从右向左跳过可信代理、仅可信 remote 才读头）；`AuthController` 改用解析器 | `ClientIpResolverTest`、`#clientIpResolutionRespectsTrustBoundary` |
| F9 | `TokenAuthenticationFilter` 只信 JWT 声明/Redis 会话，不校验 DB 用户启用/角色；DB 直接停用或改角色后旧 token 继续有效/沿用旧角色 | 每请求 DB 加载用户：不存在/停用/删除不建立认证；角色以 DB 为准 | `TokenAuthenticationFilterTest`、`#databaseDisableTakesEffectImmediately`、`#databaseRoleChangeIsAuthoritative` |
| F10 | refresh 后旧 access 仍有效；禁用用户/改密遗留会话可继续 refresh；refresh 未校验 tokenVersion | `AuthServiceImpl.refresh`：校验 DB 用户启用/删除、以 DB 角色签发、校验会话 tokenVersion、轮换时拉黑旧 access `jti`、失败清理会话 | `#refreshRotatesTokensAndOldTokensAreInvalidated`、`#databaseDisableTakesEffectImmediately`、`#tokenVersionChangeInvalidatesSessionAndRefresh` |
| F11 | `admin` 可踢出 `super_admin` 会话（与用户管理防越权规则不一致） | `AuthServiceImpl.kickSession` / `kickAllSessions` 增加保护 | `#adminCannotKickSuperAdminSession` |
| F12 | 受保护接口 CORS 预检被安全层 401 拦截 | `SecurityConfig` 启用 `.cors(withDefaults())` 复用 `CorsConfig` | `#corsPreflightIsHandledBeforeAuthentication`、`#corsActualRequestsRespectAllowedOrigins` |
| F13 | 已认证访问未知路由返回 404 但响应体为空/Boot 默认错误结构；未认证访问 `/actuator/**` 被路由存在性判断误判为 404 | 新增 `NotFoundExceptionAdvice` 统一 `ResponseVO` 404；`RestAuthenticationEntryPoint` 将 `/actuator/**` 视为受保护路由（未认证 401） | `#authenticatedUnknownRouteReturns404`、`#unauthenticatedRequestsReturn401AndUnknownRoutesReturn404`、`#adminSessionMonitorMenuAndActuatorPermissions` |
| F14 | `SystemMonitorIntegrationTest` 硬编码 Redis DB=1，导致任意隔离 DB 运行失败 | 改为读取 `spring.data.redis.database`（测试可配置） | 全量测试（`REDIS_DB=3`）通过 |

## 9. 已确认无问题（保持现有行为）

- 四角色均可访问自身 `/auth/me`、`/auth/routes`、`/auth/sessions/me`；路由/权限来自 DB 角色菜单，不使用前端路由做授权依据。
- 未认证访问受保护接口返回 401；角色不足返回 403；未认证访问未知路由返回 404；已认证未知路由返回 404（`ResponseVO` 结构）。
- 登录失败对“密码错误/用户不存在/用户已禁用”返回相同消息和业务码，且不下发 Cookie。
- 刷新令牌仅哈希存储、仅 Cookie 下发；响应体与日志不泄露 refreshToken。
- `/projects/authorized`、`/projects/{id}/groups`、`/projects/{id}/records` 的 scorer 归属校验；提交记录按用户隔离（跨用户 404）。
- `admin` 不可改/删 super_admin、不可删除其他 admin、不可删除自己、不可改自己角色（沿用既有规则，本次补充测试）。
- `admin` 可访问 `/admin/sessions/**`、`/admin/online-users/**` 并踢普通用户会话（按维护计划预期；仅限制不可踢 super_admin）。
- `/auth/logout` 未带 `Authorization` 头返回 400；前端始终携带 token，保持既有契约。
- 安全层 403 与业务层 403（HTTP 200 + code 403）并存，属既有前端拦截器契约，未改动。

## 10. 接受风险 / 设计取舍

1. **严格单次 refresh 轮换 + 重放撤销**：旧 refresh 重放会撤销整个会话；多标签页/并发刷新若拿到同一旧 Cookie 可能互相踢下线。前端已用 `refreshPromise` 串行化；不引入宽限期（grace period）以保持简单与重放检测。若后续多标签体验问题突出，可评估短期 grace 或双 token 窗口。
2. **管理员会话可见性与同级操作**：`admin` 可查看在线用户/会话（含 IP/设备/位置）并踢普通用户及其他 admin 的会话；仅禁止踢 super_admin。与现有用户管理中 admin 可编辑非 super_admin 用户同理，属管理职责范围内的设计取舍。
3. **admin 可重置非 super_admin 用户密码**（含其他 admin）：既有 `updateUser` 行为，未改动；如需要更细粒度（仅 super_admin 可重置 admin 密码），需产品确认后另行收紧。
4. **SSE `accessToken` 查询参数**：EventSource 无法自定义请求头，仅精确 `/admin/monitor/stream` 且 super_admin 可用；URL 可能进入 nginx/代理访问日志。建议部署时对该路径日志脱敏或禁用查询串访问日志；本次未改变该兼容机制。
5. **CORS `*` 配置**：`app.cors.allowed-origins=*` 会以 `allowedOriginPatterns("*")` + 凭据运行；默认和部署模板为白名单，禁止生产使用 `*`。
6. **IP 审计可信范围**：默认信任私网段（适配 Docker/LXC nginx）。若后端端口对内网不可信客户端直接开放，可通过 `app.security.trusted-proxies` 收窄；伪造头仅影响登录审计 IP/位置，不影响认证与授权。**反代场景**：若真实客户端本身在私网，默认信任私网段会把它当作可信代理跳过，XFF 最左端（可能为客户端伪造值）可能被保留；同样仅影响审计 IP/位置，需要精确审计时应将可信代理收窄为仅反代地址/网段。
7. **Cookie 默认 `SameSite=None; Secure` + Path `/api/v1/auth/refresh`**：匹配当前 nginx `/api/v1` 去前缀部署；本地 HTTP 调试需关闭 Secure 或走 HTTPS 反代；同源部署可将 `AUTH_REFRESH_COOKIE_SAME_SITE=Lax` 降低 CSRF 面。
8. **JWT 默认占位密钥**：`application.yml` 的 `JWT_SECRET` 默认值为占位符；生产必须通过环境变量覆盖（既有部署要求，本次未验证实际环境）。`FILE_RECEIPT_SECRET` 同理。
9. **登录/刷新无限流**：本次未引入暴力破解限流/锁定（超出本 issue 范围）；建议后续在网关或应用层增加。
10. **`endProject` 与状态兜底**：测试中发现 `POST /projects/{id}/end` 只把 `status` 置为 `ended`、未调整 `end_date`，随后 `reconcileProjectStatuses` 会按 `end_date`（未来）把状态回写为 `ongoing`。这是既有项目状态逻辑问题，**非认证/授权问题**，未在本任务修改；建议另开 issue 处理（如结束项目时同步 `end_date` 或让手动结束不可被兜底覆盖）。
11. **服务层直调残留**：`ReviewerGroupServiceImpl` 的 list/detail 无角色校验、`MenuServiceImpl` 的 `isAdmin` 允许 admin、`GroupServiceImpl.getAllGroups` 允许 scorer；HTTP 层已由 `SecurityConfig` 收紧，但直接调用服务层不受保护。当前无其它入口，记录为纵深防御待改进项（本次不改服务逻辑以免扩大变更面）。
12. **`submissions` 未限制仅 normal 提交**：管理员/评审也可作为提交人，属既有行为；若产品要求仅学生提交，需另行确认。
13. **认证阶段 DB 异常采用 fail-closed 401（未改为 5xx）**：`TokenAuthenticationFilter` 在认证阶段查询 `sys_user` 遇到 DB 异常时记录错误日志并放弃建立认证（`SecurityContext` 为空，测试 `TokenAuthenticationFilterTest#databaseExceptionDoesNotAuthenticate`）；受保护接口随后由 `RestAuthenticationEntryPoint` 统一返回与未认证相同的 401，而不是 5xx。**后果**：数据库短暂不可用时，已登录用户可能被前端按“登录失效”清理本地会话，数据库恢复后需要重新登录（期间业务读写同样会失败）；好处是认证状态不确定时默认拒绝、不泄露内部错误，并保持前端既有 401 处理契约。这是有意的 fail-closed 取舍，本次确认保留、**不改为 5xx**；若后续需要区分“会话失效”与“依赖故障”，可评估返回 5xx/`retryable` 并同步前端避免误清会话（需前后端协同，另行设计）。

## 11. 未验证 / 未覆盖

- 真实生产 nginx/LXC 环境下的 Cookie Path/Secure/SameSite 行为与 HTTPS 配置（本次使用 MockMvc + 测试库验证逻辑；部署拓扑由 nginx 配置决定）。
- 真实 nginx 反代下客户端位于私网时的 XFF 解析结果与审计 IP 准确性（默认信任私网段会跳过私网客户端，见 §6.4/§10.6；仅影响审计与位置，不影响鉴权）。
- DB 短暂故障时认证 fail-closed 401 对前端会话清理/重新登录体验的实际影响（§10.13；“不建立认证”有单元测试，未做真实 DB 故障注入）。
- 生产 `APP_CORS_ALLOWED_ORIGINS`、`AUTH_REFRESH_COOKIE_*`、`JWT_SECRET`、`FILE_RECEIPT_SECRET` 实际取值。
- 多标签并发 refresh 的真实浏览器行为（服务端语义已测试；前端串行化逻辑由前端任务验证）。
- 登录/刷新暴力破解限流、审计日志集中收集与告警。
- `/actuator` 除 `health` 外的端点暴露情况（默认仅 health；如需暴露需同时调整 `management.endpoints.web.exposure` 与安全规则）。
- 移动端/第三方客户端对 Cookie 刷新流程的兼容性。

## 12. 前端 F03/F04 与部署联动要求

1. **接口访问变化**（非管理员页面不要调用）：
   - 仅 admin/super_admin：`GET /projects`、`/projects/overview`、`POST/PUT /projects/**`、`/projects/*/end`、`/projects/*/statistics/**`、`/projects/*/export/**`、`/statistics/**`、`/groups/**`、`/reviewer-groups/**`、`/users/**`（`/users/me/password` 除外）、`/scoring-standards/overview`、`POST/PUT /scoring-standards/**`、`/admin/sessions/**`、`/admin/online-users/**`、`/admin/users/**`。
   - 仅 super_admin：`/admin/menus/**`、`/admin/monitor/**`、`/actuator/**`。
   - 已核对当前前端调用：normal/scorer 首页/打分页使用 `/projects/authorized`、`/projects/{id}/groups`、`/projects/{id}/records`、`/scoring/**`、`/submissions/**`、`GET /scoring-standards/{id}`，不受影响。
2. **`GET /projects/{id}` 归属**：scorer 仅能读取已分配项目；普通用户 403。前端只在已授权项目上下文调用该接口；若页面存在直接按 ID 访问未授权项目的逻辑需处理 403。
3. **创建用户**：`admin` 提交 `role=super_admin` 将返回业务 `code=400`（HTTP 200）并提示“无权创建超级管理员”；非法角色在参数校验阶段返回 HTTP 400。前端表单应限制 admin 的角色下拉项（与后端一致），但后端已兜底。
4. **登录/刷新契约不变**：`POST /auth/login` 请求体 `{username,password}`，响应 `data.token/sid/expireTime/userInfo`；refresh Cookie 属性默认 `HttpOnly; Secure; SameSite=None; Path=/api/v1/auth/refresh`，`POST /auth/refresh` 请求体 `{sid}` + 浏览器自动携带 Cookie。
   - 若前端通过同源 `/api/v1` 反代访问（当前默认），Cookie 可正常写入/携带；**若直连跨域后端**，登录请求也必须开启 `withCredentials: true`（当前 `refreshClient` 已开启，普通 `service` 未开启），且后端 `APP_CORS_ALLOWED_ORIGINS` 需包含前端 Origin。
   - 刷新失败（HTTP 200 + code 401）时前端应清理登录态并跳登录；旧 access token 在刷新成功后立即失效，前端必须用新 token 替换本地存储后再发业务请求。
5. **登出**：继续携带 `Authorization` 头；后端会清 Cookie 并撤销当前会话。缺少头返回 400（正常前端不会触发）。
6. **错误处理**：安全层 401/403/404 与既有业务层 `code` 错误并存；前端拦截器需同时处理 HTTP 401/403/404 与 HTTP 200 的 `code` 401/403/404（现有 `request.js` 已处理）。
7. **部署**：
   - 保持 nginx `/api/v1/` 去前缀 + `X-Real-IP`/`X-Forwarded-For` 设置；本次 `ClientIpResolver` 已兼容 `$proxy_add_x_forwarded_for`，无需改 nginx。
   - 生产建议设置 `APP_CORS_ALLOWED_ORIGINS` 为实际前端域名（不要 `*`）；HTTPS 下保持 `AUTH_REFRESH_COOKIE_SECURE=true`、`SAME_SITE=None`；若前后端同源部署可评估 `SameSite=Lax`。
   - 如后端可能被不可信内网直达，设置 `APP_SECURITY_TRUSTED_PROXIES`（或 `app.security.trusted-proxies`）为 nginx 地址/网段。
   - `JWT_SECRET`、`FILE_RECEIPT_SECRET` 必须为强随机值且不与默认占位符一致（既有要求）。

## 13. 测试清单与运行

### 13.1 新增/修改测试文件
| 文件 | 类型 | 用例数 | 覆盖 |
| --- | --- | --- | --- |
| `src/test/java/com/eval/gameeval/integration/auth/AuthRbacMatrixIntegrationTest.java` | MockMvc 集成（真实 DB+Redis，事务回滚） | 15 | 四角色核心读写矩阵、401/403/404、项目归属、统计/导出、用户管理、提分修复、小组/评审组/标准、打分、提交隔离、管理端会话/监控/菜单/Actuator |
| `src/test/java/com/eval/gameeval/integration/auth/AuthSessionRotationIntegrationTest.java` | MockMvc 集成 | 13 | Cookie 属性、登录失败、刷新轮换/重放、禁用手动/DB、角色变更、tokenVersion、登出、踢会话、super_admin 保护 |
| `src/test/java/com/eval/gameeval/integration/auth/AuthCorsProxyAndLoggingIntegrationTest.java` | MockMvc 集成 | 4 | CORS 预检/实际请求、代理 IP 信任、日志脱敏端到端 |
| `src/test/java/com/eval/gameeval/integration/auth/BaseAuthWebIntegrationTest.java` | 基类 | - | MockMvc + 事务 + `test-fixtures.sql` + `auth-fixtures.sql` + Redis 清理 |
| `src/test/java/com/eval/gameeval/security/ClientIpResolverTest.java` | 单元 | 7 | 代理边界、XFF 从右向左、X-Real-IP、IPv6/端口、非法配置 |
| `src/test/java/com/eval/gameeval/security/TokenAuthenticationFilterTest.java` | 单元（Mockito） | 13 | Bearer/SSE 查询参数范围、DB 启用/角色权威、异常处理 |
| `src/test/java/com/eval/gameeval/auth/SensitiveLogMaskingTest.java` | 单元 | 6 | DTO/嵌套/集合/Cookie/ResponseEntity 脱敏、LogAspect 正常/异常路径 |
| `src/test/resources/db/auth-fixtures.sql` | 夹具 | - | 用户 9005/9006、标准/小组/评审组/项目 9001/9002、评分记录、提交记录 |
| `src/test/java/com/eval/gameeval/integration/service/SystemMonitorIntegrationTest.java` | 既有修正 | 1 处断言 | Redis DB 断言跟随配置（不再硬编码 1） |
| `src/test/java/com/eval/gameeval/service/AuthServiceImplTest.java` | 既有修正 | 1 处 stub | refresh 新增 DB 用户校验所需 stub |

### 13.2 测试命令
```bash
# 全量（隔离库 gameeval_test_auth，Redis DB 3）
REPO_DIR=/root/gameeval-sys/.work/wt-backend-auth TEST_DB=gameeval_test_auth REDIS_DB=3 \
  /root/gameeval-sys/.work/run-be-tests.sh test

# 全量 verify（含 JaCoCo 30% 覆盖率检查）：已通过（Tests run: 115, Failures: 0, Errors: 0）
REPO_DIR=/root/gameeval-sys/.work/wt-backend-auth TEST_DB=gameeval_test_auth REDIS_DB=3 \
  /root/gameeval-sys/.work/run-be-tests.sh verify

# 仅本任务新增/相关测试
REPO_DIR=/root/gameeval-sys/.work/wt-backend-auth TEST_DB=gameeval_test_auth REDIS_DB=3 \
  /root/gameeval-sys/.work/run-be-tests.sh test \
  -Dtest='AuthRbacMatrixIntegrationTest,AuthSessionRotationIntegrationTest,AuthCorsProxyAndLoggingIntegrationTest,ClientIpResolverTest,TokenAuthenticationFilterTest,SensitiveLogMaskingTest,AuthServiceImplTest'
```

### 13.3 测试实现注意
- Auth Web 集成测试继承 `BaseAuthWebIntegrationTest`：`MockMvc` + `@Transactional` + `@Sql`，夹具与测试内写库对同一线程请求可见并自动回滚；Redis 仅清理 `auth:*`、`project:*`、`scoring:*`、`overview:*`、`statistics:*` 测试键。
- 直接通过 JdbcTemplate 模拟“外部 DB 变更”后调用 `SqlSessionTemplate.clearCache()`，消除测试事务内 MyBatis 一级缓存跨请求复用（等价生产每请求独立 SqlSession）。
- 测试不依赖生产凭据/数据；仅使用隔离测试库和 Redis DB 3。

## 14. 关键代码位置

| 文件 | 变更 |
| --- | --- |
| `config/SecurityConfig.java` | `.cors()`、管理端/超管规则、`/users/me/password` 顺序、项目/统计/导出/小组/评审组/标准/菜单/会话规则 |
| `security/ClientIpResolver.java`（新增） | 代理信任边界与客户端 IP 解析 |
| `interceptor/TokenAuthenticationFilter.java` | 每请求 DB 用户启用/角色校验；SSE 路径精确匹配 |
| `interceptor/NotFoundExceptionAdvice.java`（新增） | 已认证未知路由统一 404 `ResponseVO` |
| `interceptor/RestAuthenticationEntryPoint.java` | `/actuator/**` 未认证按受保护路由返回 401 |
| `controller/AuthController.java` | 移除 login/logout/refresh `@LogRecord`；改用 `ClientIpResolver` |
| `service/impl/AuthServiceImpl.java` | 登录禁用校验、refresh DB 用户/角色/tokenVersion/旧 access 拉黑/清理、踢 super_admin 保护、当前用户启用校验 |
| `security/AuthSessionStore.java` | 会话保存 `tokenVersion` |
| `aspect/LogAspect.java` + `aspect/SensitiveDataMasker.java`（新增） | `@LogRecord` 参数/返回值统一脱敏 |
| `service/impl/ProjectServiceImpl.java` | `getProjectDetail` 管理员或 `project_scorer` 归属校验 |
| `service/impl/UserServiceImpl.java` + `models/DTO/User/UserCreateDTO.java` | 创建用户角色白名单 + admin 不可创建 super_admin |
| `docs/security/rbac-matrix.md`（本文件） | 权限矩阵与审计结论 |

## 13. Wave 3 补充（2026-12-23）

- F07-B（#33）：OpenAPI 文档路径仅 `ROLE_super_admin`；`OPENAPI_ENABLED=false` 关闭生成/UI（404）；契约快照 `docs/api/openapi.json` 由 `OpenApiContractTest` 在 `clean verify` 校验。
- G06-B（#35）：`RequestIdFilter` 先于安全链为所有响应写入 `X-Request-Id` 与 MDC；CORS 暴露该头；未改动响应体与既有 401/403/404 结构。
- B08（#32）：统计/缓存一致性测试见 `docs/operations/statistics-consistency.md`；并发摘要重建死锁为已知未修项。
- B09（#26 / PR #44）：补充认证阶段 DB 异常 fail-closed 401（未改为 5xx）与反代下私网客户端 IP 审计风险说明（仅文档澄清，未改安全行为）。

## AI 能力权限矩阵

| 后端路径 | 未登录 | normal / scorer | admin / super_admin |
| --- | --- | --- | --- |
| GET /ai/capabilities | 401 | 200，能力关闭 | 200，按当前身份、开关和可用配置计算 |
| POST /ai/scoring-standards/drafts 及 /revise | 401 | 403 | 校验配置、幂等键和额度后同步生成 |
| POST /ai/scoring-standards/drafts/async 及 /revise/async | 401 | 403 | 异步任务沿用同步校验和计量 |
| GET /ai/scoring-standards/drafts/tasks/{taskId} | 401 | 403 | 重查角色与开关。仅发起人可读，非本人或过期返回业务 404 |
| GET /projects/{projectId}/ai-reports 及 /{reportId}、/{reportId}/export | 401 | 403 | 项目须启用且未删除，详情和导出同时匹配项目与报告。仅就绪报告允许下载 |
| POST /projects/{projectId}/ai-reports 及 /{reportId}/retry | 401 | 403 | 同上。新建或重试校验请求者和操作键，重试还要求 FAILED 且可重试 |
| GET /projects/{projectId}/score-reviews 及 /{groupId} | 401 | 403 | 限管理权限和启用互评的项目。评分截止前不返回样本数、版本与内容 |
| POST /projects/{projectId}/score-reviews/{groupId} | 401 | 403 | 手动提交版本和幂等键。会话、角色、项目、小组、截止状态及版本在执行前和交付前重新核对 |
| 作业 AI 评分相关 `GET /submissions/grading-*`、`/{id}/ai-score`、`POST /{id}/score`、`PUT /{id}/score/finalize`、`POST /{id}/return` | 401 | normal 403；scorer 仅限分配项目（越权业务 403） | admin/super 可访问全部未删除项目；`GET /submissions/{id}` 也在服务层校验。AI 结果仅当前版本 `READY` 可读，不触发模型 |
| `GET/PUT /admin/ai-settings`（AI 运行配置界面） | 401 | 403 | 仅 super_admin 可读写；admin 403 | 界面菜单 `super-ai-settings` 仅授权 `super_admin`。Key 只写不读；读取仅返回 `apiKeyConfigured`/`apiKeySource`；加密主密钥默认拒绝占位值 |

Spring Security 限制路径，服务层读取当前主体并核对账号启用状态及角色。后端在外呼前和返回前复核。模型接口不使用记录参数或响应体的日志切面，不记录上游异常正文、输入或生成结果。审计保存输入指纹、操作标识摘要、模型和版本、状态、时间与计量。客户端使用随机幂等键，服务端仅保存其 SHA-256 摘要。标准的显式创建、编辑只记录操作、耗时与结果状态。MyBatis 改用 SLF4J，Mapper 默认 INFO，避免向控制台写入 SQL 参数和结果正文。测试见 `integration/ai` 和 `AiProviderClientTest`。

报告由项目内管理员共享。开关或必要配置失效时，生成、历史、详情、重试和导出均返回 503。任务领取、外呼、发布时核对原请求者的数据库权限、项目状态和租约。原始别名映射与标准摘要仅留在受控快照中，模型和浏览器都只接触匿名句子。禁止记录请求或供应商响应正文，备份按敏感业务数据保护。覆盖见 `AiReportWebIntegrationTest`、`AiLeaseIntegrationTest`。
