# API 契约（OpenAPI 3 / springdoc）

F07-B（Issue #33）建立的可重复生成 API 契约与 CI 校验机制。本文档说明契约位置、生成/更新命令、访问与安全策略、CI 校验方式、版本化与兼容策略以及已知限制。

## 1. 契约与产物

项目创建结果、项目详情与列表、小组、评分记录（含明细）及用户批量查询中的长整型 ID 均以十进制字符串返回。客户端使用字符串比较和传参，避免相邻大整数合并。数值分数和分页字段保持原类型。

管理员编辑项目时使用 `GET /projects/{projectId}/groups?management=true` 获取全部作品组。个人评分使用默认视图，兼任管理员也须排除本组。

管理员读写 `/projects/{projectId}/peer-roster`。GET 返回 `enabled`、`editable`、字符串 `revision`（未启用为 `"0"`）、作品组和项目评分人。PUT 携带原版本、读取时的全部作品组 ID 数组 `groupIds` 和完整 `members`，每项为 `{userId,groupId,reviewOnly}`。分组时传项目内组 ID 和 false，仅评审时传 null 和 true。成员的 `available=false` 表示账号已停用或删除。此时不可启用，缺失分配、重复或额外成员也均拒绝。业务码 409 时请重新读取当前版本及可编辑状态。

| 产物 | 路径 | 说明 |
|---|---|---|
| OpenAPI 3 契约快照 | [`docs/api/openapi.json`](./openapi.json) | 由 springdoc 从真实 Controller / DTO / VO 自动生成并规范化；**已纳入版本控制，禁止手工编辑** |
| 契约测试 | `src/test/java/com/eval/gameeval/openapi/OpenApiContractTest.java` | 快照比对、Controller 覆盖率、访问控制、敏感信息检查（5 个用例） |
| 关闭开关测试 | `src/test/java/com/eval/gameeval/openapi/OpenApiDisabledTest.java` | `OPENAPI_ENABLED=false` 时契约与 UI 均不可访问（1 个用例） |
| 生成/更新脚本 | `scripts/export-openapi.sh` | 更新快照或仅校验 |
| 运行时代码 | `src/main/java/com/eval/gameeval/config/OpenApiConfig.java` | API 元信息、`bearerAuth` 安全方案、移除环境相关 servers |
| 运行时端点 | `GET /v3/api-docs`（JSON）、`/v3/api-docs.yaml`、`/swagger-ui.html` | 仅 `ROLE_super_admin` 可访问；可整体关闭 |

契约覆盖全部 Controller 的业务映射（`OpenApiContractTest` 动态遍历 `RequestMappingHandlerMapping`，断言每个路径与 HTTP 方法都出现在契约中）。首批重点：Auth、User、Project、Scoring Standard、Scoring Record、Statistics（平台/项目统计与导出）。

## 2. 依赖选型与生成机制

- 依赖：`org.springdoc:springdoc-openapi-starter-webmvc-ui`，版本由 `pom.xml` 的 `<springdoc.version>` 管理，当前 **2.5.0**。
- 选型依据：springdoc 官方兼容矩阵中 `Spring Boot 3.2.x` 对应 `2.3.x–2.5.x`，2.5.0 是 2.5 线最新版本（2.5.0 自身基于 Spring Boot 3.2.4 构建）；`2.6.x` 对应 Boot 3.3、`2.7.x–2.8.x` 对应 Boot 3.4、`2.8.x–2.10.x` 对应 Boot 3.5，`3.x` 才面向 Boot 4 / Jackson 3。
- 传递依赖（实测 `mvn dependency:tree`）：`swagger-core-jakarta 2.2.21`、`swagger-ui 5.13.0`（webjar）、`swagger-annotations-jakarta`/`swagger-models-jakarta 2.2.21`、`jackson-dataformat-yaml 2.18.13`（随 Jackson BOM）、`commons-lang3` 等；Maven Central metadata 与 OSV（`api.osv.dev`，2026-12-23 查询 `2.5.0` 及上述传递依赖）除 `commons-lang3` 外无已知公告。
  - `springdoc 2.5.0 → swagger-core-jakarta 2.2.21` 传递引入 `commons-lang3 3.13.0`（Boot 3.2.12 托管），OSV 命中 `GHSA-j288-q9x7-2f5v`（`ClassUtils.getClass` 超长输入不可控递归，`< 3.18.0` 受影响）；已在 `pom.xml` 用 `<commons-lang3.version>3.18.0</commons-lang3.version>` 覆盖为修复版本，OSV 复检无公告。该依赖仅由 swagger-core 使用（实测依赖树），后续随 Boot/springdoc 升级可重新评估。
- 生成方式：springdoc 在运行时读取 Spring MVC 映射、Bean Validation 注解与 Jackson 模型自动生成，不维护手写 YAML。
  - `OpenApiConfig` 提供 `info`（标题 `GameEvalSys API`、版本取 `app.version`、统一响应/错误语义说明）、全局 `bearerAuth`（JWT Bearer）安全方案；
  - Controller 类使用 `@Tag` 提供分组与中文说明；`/auth/login`、`/auth/refresh` 使用 `@SecurityRequirements` 显式声明无需认证；
  - 3 个导出接口使用 `@Operation` + `@ApiResponse` 描述二进制文件流（`xlsx` / `csv`）；SSE `/admin/monitor/stream` 声明 `text/event-stream`；
  - 其余接口的 summary 由方法名自动派生，响应体为 `ResponseVO<T>` 泛型自动展开的 schema。
- `application.yml` 配置（`springdoc.*`，顶层）：
  - `springdoc.api-docs.enabled` / `springdoc.swagger-ui.enabled` = `${OPENAPI_ENABLED:true}`；
  - `springdoc.default-produces-media-type: application/json`（导出/SSE 等显式声明 content 的接口不受影响）；
  - `springdoc.writer-with-order-by-keys: true`（稳定 key 顺序）。
- 快照规范化（`OpenApiContractTest#canonicalJson`）：移除 root `servers`（`OpenApiConfig` 同时通过 `ServerBaseUrlCustomizer` 禁止 springdoc 回填 `http://localhost` 等运行环境地址）；递归排序对象 key；对顺序不稳定数组排序（`tags`、`parameters`、`required`、`security`）；统一 2 空格缩进 + 末尾换行。
- 契约中不包含任何密钥、口令、Token 或测试凭据；`jwt.secret` / `FILE_RECEIPT_SECRET` 等配置项不会进入 OpenAPI，测试对此有断言。

## 3. 访问与安全策略

`SecurityConfig` 在放行 `/auth/login`、`/auth/logout`、`/auth/refresh` 之后、其他规则之前增加精确匹配：

```java
.requestMatchers(
        "/v3/api-docs", "/v3/api-docs/**", "/v3/api-docs.yaml",
        "/swagger-ui.html", "/swagger-ui/**"
).hasAnyAuthority("ROLE_super_admin")
```

行为矩阵（由 `OpenApiContractTest` / `OpenApiDisabledTest` 固定）：

| 请求 | 未认证 | admin / scorer / normal | super_admin | `OPENAPI_ENABLED=false`（任意身份） |
|---|---|---|---|---|
| `/v3/api-docs`、`/v3/api-docs/**`、`/v3/api-docs.yaml` | 401 | 403 | 200 | 404 |
| `/swagger-ui.html` | 401 | 403 | 302 → `/swagger-ui/index.html` | 404 |
| `/swagger-ui/**`（静态资源） | 404 或 401（既有“未知路由 404”语义；不暴露内容） | 403 | 200 | 404 |

- 默认值评估：默认**开启**，因为契约生成是开发/联调/CI 校验与前端类型生成的基础，且已由 `ROLE_super_admin` 严格保护；生产如不需要在线文档，建议设置 `OPENAPI_ENABLED=false`（契约生成与 Swagger UI 均不注册，返回 404）。
- 环境变量：`OPENAPI_ENABLED`（默认 `true`）。当前 `deploy/` 的 compose `.env` 未透传该变量；若生产要关闭，需在部署层 `backend` 服务 `environment` 增加 `OPENAPI_ENABLED: ${OPENAPI_ENABLED}` 并在 `.env.example` 中声明（本次任务写作用域不含 `deploy/`，待 Lead 合并时统一补充；未设置时默认为开启且仅 super_admin 可访问）。
- 关闭验证：`OpenApiDisabledTest` 以 `springdoc.api-docs.enabled=false` / `springdoc.swagger-ui.enabled=false` 启动上下文，super_admin 访问上述路径均返回 404。
- 注意：`/v3/api-docs` 的访问控制仅由 Spring Security 保证；如通过 nginx 直接暴露后端，请在网关层同样限制或保持 `OPENAPI_ENABLED=false`。
- 未认证访问 `/swagger-ui/**` 静态资源返回 404 而非 401 属于既有 `RestAuthenticationEntryPoint` 行为（仅 `RequestMappingHandlerMapping` 中的路由被视为存在；静态资源不在其中），不会泄露任何契约内容；角色不符合时（已认证）由 `RestAccessDeniedHandler` 返回 403。

## 4. 更新与校验

```bash
# 1) 更新快照（默认使用 scripts/run-backend-tests.sh 启动/复用 deploy/test 隔离 MariaDB + Redis）
./scripts/export-openapi.sh
./scripts/export-openapi.sh --update

# 2) 仅校验（契约测试 + 关闭开关测试；不写快照）
./scripts/export-openapi.sh --check

# 3) 直接运行单个/全部契约测试（宿主机 JDK17 + Maven，需已启动隔离 DB/Redis）
./mvnw -B -ntp test -Dtest=OpenApiContractTest -Dopenapi.update=true   # 更新快照
./mvnw -B -ntp test -Dtest=OpenApiContractTest,OpenApiDisabledTest    # 校验

# 4) 使用其他测试运行器（如隔离 worktree 的 .work/run-be-tests.sh）
TEST_RUNNER=/root/gameeval-sys/.work/run-be-tests.sh \
REPO_DIR=/root/gameeval-sys/.work/wt-backend-openapi TEST_DB=gameeval_w3_openapi REDIS_DB=5 \
./scripts/export-openapi.sh --check
```

- 更新模式：`-Dopenapi.update=true`（或环境变量 `OPENAPI_UPDATE=true`，脚本使用前者；Maven CLI 的 `-D` 会传递给 surefire 测试 JVM）时，`OpenApiContractTest` 在通过基本结构与安全断言后写入快照并跳过比较。
- 快照路径：默认 `docs/api/openapi.json`（从工作目录向上查找含 `pom.xml` 与 `docs/` 的仓库根）；可用 `-Dopenapi.snapshot=<path>` / `OPENAPI_SNAPSHOT=<path>` 覆写。容器化运行器把仓库挂载为 `/app`，相对路径写入即落到宿主工作树。
- 校验模式：测试解析快照并按同一规则规范化后与当前生成结果逐字符比较；不一致时失败信息列出新增/删除的 `paths`、`components.schemas`、各路径新增/删除的 HTTP 操作以及 `info` 变化，并提示运行 `./scripts/export-openapi.sh`。
- 可重复生成：同一版本连续请求 `/v3/api-docs` 两次规范化结果必须一致（`openApiDocumentIsStableAcrossRequests`）。
- CI：`.github/workflows/ci.yml` 的 `./mvnw -B -ntp clean verify` 会自动执行 `OpenApiContractTest` 与 `OpenApiDisabledTest`（与其他集成测试一样使用 CI 的 MariaDB 11.4 + Redis 7 服务容器，无需额外步骤或外部服务）。契约变更未更新快照时 CI 失败；开发者本地运行脚本更新快照并随 PR 提交。
- 修改 API 的推荐流程：改 Controller/DTO/VO/注解 → 运行 `./scripts/export-openapi.sh` → 审查 `git diff docs/api/openapi.json`（确认新增/删除/字段变更符合预期）→ `clean verify` 全绿 → 在 PR 中说明契约变更与兼容性影响。

## 5. 版本化与兼容策略

- 契约快照与代码同仓库、同 PR 评审、同版本发布；`info.version` 取 `app.version`（默认 `0.0.1-SNAPSHOT`，可由 `APP_VERSION` 注入），不引入独立的 API 版本号或 URL 版本前缀（当前 API 仍为单版本，不重设 REST 路径）。
- 兼容性判断以快照 diff 为准：新增路径/可选字段/新增枚举值通常向后兼容；删除/重命名路径、方法、响应字段、修改必填性或类型属于破坏性变更，必须在 PR 中标注并同步前端、Postman/历史文档与发布说明。
- 快照由测试自动校验，防止“接口已改、文档/前端类型未同步”的漂移；测试失败即视为契约变更检查未通过。
- 本机制不生成前端 TypeScript 类型；前端可按需从 `docs/api/openapi.json` 使用标准工具（如 `openapi-typescript`）生成，不在本次后端任务范围内。
- 升级注意：Boot 升到 3.3+ 需同步升级 springdoc 到 2.6+；Boot 4（Jackson 3）需 springdoc 3.x。升级后必须运行 `./scripts/export-openapi.sh` 并评审快照差异（springdoc 版本升级可能改变 schema 名称、operationId 规则或排序）。升级依赖前按 `docs/dependencies/` 的审计流程核验新版本及传递依赖。

## 6. 限制与未验证项

- **错误响应未逐接口建模**：业务错误通常为 HTTP 200 + `ResponseVO.code`（400/401/403/404/409/500），401/403/404 由安全层/过滤器返回；这些语义写在契约 `info.description` 与 [`docs/security/rbac-matrix.md`](../security/rbac-matrix.md)，未为每个操作声明 4xx/5xx 响应 schema。
- **RBAC 未按操作表达**：契约只声明全局 `bearerAuth` 与 `/auth/login`、`/auth/refresh` 的公开例外；各接口所需角色仍以 `SecurityConfig`、Service 归属校验与 `docs/security/rbac-matrix.md` 为准，未写入 operation 的 `description`/扩展字段。
- **二进制导出**：导出接口已声明 `xlsx`/`csv` 媒体类型与说明，但因 Controller 返回 `void` 并直接写 `HttpServletResponse`，OpenAPI 无法描述具体响应体 schema/文件名；下载行为以实际响应头 `Content-Disposition` 为准。
- **SSE**：`/admin/monitor/stream` 声明为 `text/event-stream`，schema 为 springdoc 对 `SseEmitter` 的默认映射，未描述事件负载结构。
- **描述粒度**：大部分 operation 只有方法名派生的 summary 与 `@Tag` 分组，字段级 `description`/示例/错误码未逐一补充；Javadoc 默认不进入契约。后续可按需补充 `@Operation`/`@Schema`，改动后重新生成快照。
- **运行环境**：契约测试使用 MockMvc + 隔离 MariaDB/Redis + `test` profile，未验证真实反向代理/HTTPS/生产部署下 Swagger UI 的静态资源与重定向；`/swagger-ui` 的实际可访问性依赖部署层网络策略。
- **未执行外部规范校验器**：测试校验了 OpenAPI 3 版本、结构、全部 Controller 映射覆盖、安全方案与快照一致性；未接入独立 OpenAPI validator 或前端 TS 生成实测。
- **版本与生态风险**：Spring Boot 3.2.12 与 springdoc 2.5.0 均非当前主线（Boot 3.2 已 EOL）；后续升级需按 `docs/dependencies/dependency-audit-2026-12-23.md` 推进并重新生成/评审契约快照。

## 7. 文档索引（供 README / ARCHITECTURE 合并）

- `README.md`（文档/接口章节）：API 契约与快照位于 `docs/api/openapi.json`，说明与更新/校验命令见 [`docs/api/README.md`](./README.md)；`/v3/api-docs` 与 `/swagger-ui/**` 仅 `super_admin` 可访问，生产可通过 `OPENAPI_ENABLED=false` 关闭；契约测试已纳入 `clean verify`。
- `ARCHITECTURE.md`（API/文档与安全约定）：springdoc 2.5.0 自动生成 OpenAPI 3 契约；`OpenApiConfig` 提供元信息与全局 `bearerAuth`，`SecurityConfig` 保护 `/v3/api-docs/**` 与 `/swagger-ui/**`（仅 `ROLE_super_admin`，`OPENAPI_ENABLED=false` 可关闭）；快照 `docs/api/openapi.json` 由 `OpenApiContractTest` 在 `clean verify` 中校验，更新命令 `./scripts/export-openapi.sh`。
- `docs/security/rbac-matrix.md`（接口矩阵补充一行）：`/v3/api-docs`、`/v3/api-docs/**`、`/v3/api-docs.yaml`、`/swagger-ui.html`、`/swagger-ui/**` → 仅 `super_admin`（未认证 401/404，非 super_admin 403；`OPENAPI_ENABLED=false` 时 404）。
- `deploy` 文档（可选）：生产若需关闭在线文档，在 backend `.env`/compose 增加 `OPENAPI_ENABLED=false`（需部署层透传；默认开启但仅 super_admin 可访问）。

## P0 评分标准草稿

以下为后端路径。浏览器经代理加 `/api/v1`。请求和响应使用 UTF-8 JSON，响应沿用 `ResponseVO` 与 `X-Request-Id`。

- `GET /ai/capabilities` 供已登录用户发现能力。只有管理员角色且后端配置完整时 `data.rubricDraft` 才为 true。按当前用户动态判断，配额余量以实际请求为准。
- `POST /ai/scoring-standards/drafts` 接收至少 20 字、最多 `data.rubricBriefMaxChars` 字的 brief（最大 8000，旧服务未返回该字段时按 2000 处理）、1–100 的整数 totalScore（默认 100）和 includeRubricLevels（默认 true）。`POST /ai/scoring-standards/drafts/revise` 将 brief 换成完整 draft 和 2–300 字 instruction。上限为 1 MiB，每个明确操作提供独立的 `Idempotency-Key`，仅允许 1–96 个英文字母、数字、点、下划线、冒号和连字符。网络重放保留原键。
- 当能力响应 `data.rubricAsync=true` 时，优先向上述路径追加 `/async` 发起生成或修订。请求体与键规则相同。返回 `data.taskId` 字符串和 `data.status=PENDING`。发起人使用 `GET /ai/scoring-standards/drafts/tasks/{taskId}` 查询，`READY` 时 `data.result` 为同步结果。失败返回对应错误。任务不存在、非本人或 3 分钟已过均为业务码 404。任务保存在单实例内存，停止轮询不会撤回外呼。
- 同步接口返回 `data.generationId` 字符串、`data.draft` 和 `data.validation`。草稿无持久化标准 ID。该键已登记时，即使请求结果丢失，也只返回 HTTP 200、code 409、retryable=false。需要使用者确认新的生成动作。HTTP 400 是输入校验失败，422 表示生成内容无效或输出被截断，429 表示额度或频率超限，503 表示 AI_UNAVAILABLE 或 AI_TIMEOUT。错误详情见 data.errorCode。用量可信的截断若有剩余额度和时间，可在输出上限内扩大一次后重新生成，和校验修复共用一次机会。仍截断时为 422、AI_OUTPUT_TRUNCATED。缺失候选、用量不明的截断或上游错误返回 503，不补发。
- 只有显式保存才向 `/scoring-standards` 发送标准。指标 rubricLevels 省略或 null 在新建时表示无分档，在编辑时保留原值。传 [] 清空，传 2–5 档替换。整数端点升序连续，按下一档下界划分小数，最高档含满分。保留旧档与新分值不兼容时拒绝整单。目标总分只约束生成与调整。
- 标准详情、列表及新建结果的标准、分类、指标和分类引用 ID 序列化为十进制字符串。项目创建、列表和详情中的 `standardId` 也采用十进制字符串。创建与更新请求兼容旧数字 ID 和十进制字符串。仅修改项目名称时省略 `standardId`，保留原绑定。客户端不得用 Number 转换 64 位 ID。

## 管理员统计报告

能力开关为 `GET /ai/capabilities` 的 `data.statisticsReport`。以下路径相对 `/projects/{projectId}/ai-reports`，项目和报告 ID 均用十进制字符串。未登录 401，角色不足 403，能力不可用 503。不存在、停用、删除和跨项目资源统一为 HTTP 200、业务码 404。

| 方法与后缀 | 行为 |
| --- | --- |
| POST 根路径 | 无请求体。受理返回 HTTP 202、code 200 和报告。无有效样本返回 422、NO_VALID_SAMPLES，不排队 |
| GET 根路径 | page 从 1 开始，size 默认 10、最大 100。返回 items、page、size、total，按创建时间及 ID 降序，列表省略正文 |
| GET `/{reportId}` | 返回 reportId、projectId、createdAt、status、asOf、errorCode、retryable 和 content。asOf 为快照读时刻，冻结前为空。时间带 +08:00 |
| POST `/{reportId}/retry` | 无请求体。仅可重试的 FAILED 能以新键重试，复用原快照，原来未冻结时重新采集。返回同一报告 ID |
| GET `/{reportId}/export?format=docx` 或 `pdf` | 仅 READY 返回附件。未就绪为 JSON、业务码 409。不会再读评分或调用模型 |

两个 POST 都要求与评分草稿同格式的 `Idempotency-Key`。同一管理员的同键同操作返回原资源，跨操作复用为业务码 409。重新生成用新键。GENERATING 可轮询，FAILED 只在 retryable 为真时允许人工重试，AI_USAGE_UNKNOWN 需先核账。运行审计保留原始安全错误码。REPORT_THRESHOLDS_INVALID 表示阈值配置无效，修正后可显式重试。READY 的 content 含 executiveSummary、overallAnalysis、teachingSuggestions、facts、clues、limitations 六组匿名字符串。模型从各栏候选整句中选择，服务端完成渲染。每栏最多提供前 24 个候选，存档和导出保留完整事实、线索和限制。

## 互评截止后的教师复核

`GET /ai/capabilities` 的 `data.submissionReview` 表示管理员是否可以使用此能力。仅针对互评评分，不读取上传件。以下路径相对 `/projects/{projectId}/score-reviews`，项目和组 ID 均为十进制字符串。

| 请求 | 返回 |
| --- | --- |
| GET 根路径 | 项目内作品组的 `groupId` 和 `groupName`。普通项目与不可用项目为空列表 |
| GET `/{groupId}` | `eligible`、`limitation`。仅过评分截止时间才返回 `count`、`asOf` 和 `version`。未截止的空值可能省略 |
| POST `/{groupId}` | 请求体 `{"version":"当前查询返回的版本"}`，附 `Idempotency-Key`（1–96 个 ASCII 字母、数字或 `._:-`）。返回组级依据 `points[{key,text}]`、限制、版本、样本数与截至时间 |

会话无效或角色不足由安全层返回 401/403。未关联的小组或普通项目详情为业务码 404。截止前、少于三位有权限的评分人交分、版本变化、重复或并发请求返回业务码 409。收到 409 后先重新查询，禁止自动重放。无效模型输出为 422，限流或超额为 429，能力关闭或服务异常为 503。结果仅同步返回一次，无历史查询或改分接口。显示前和查看期间用 GET 复查版本，身份、版本或资格变化后丢弃结果。

## 项目答辩材料

- 创建或更新项目时，`submissionPptMode` 可选 `REQUIRED`（必交）、`OPTIONAL`（选交）、`DISABLED`（不收取）。创建时缺省必交，更新省略时保留原值。它与整份作业的 `submissionRequired` 独立。学生通过 `GET /submissions/my/projects` 获取当前要求，项目 ID 使用十进制字符串。
- `POST /submissions` 始终要求项目文件和有效回执。提交答辩材料须同时提供 `pptReceipt`、`pptPath`、`pptHash`、`pptSize`、`pptOriginalName`，以签名回执为准。选交时可整组省略，不收取时必须省略。重交以本次为准，未附答辩材料会清除原引用。
- 旧 `POST /submissions/callback` 只接受必交模式下已有完整记录的同文件通知，不能替换附件。选交和不收取模式请使用正式提交接口。

## 教师审阅与作业下载

- `GET /submissions/grading-list` 在教师有权查看的当页记录上附加 `aiSummary`，含任务状态、短评、总分、满分、置信度和失败码。无任务或版本不符时省略，学生提交历史不返回摘要。
- `GET /submissions/{id}/ai-score` 的 `dimensionScores` 按标准排序。每项附带 `categoryId`、`categoryName`、`categoryDescription`、`description` 和 `rubricLevels`。新评分保留当时标准，旧评分按指标 ID 补充可查的现行元数据。提交和评分相关 ID 使用十进制字符串。
- `GET /submissions/{submissionId}/files/{fileType}` 需要登录。类型为 `project` 或 `ppt`。成功时以附件形式返回原始文件流，普通用户限本人，评审限授权项目。文件不可用或无权访问返回 HTTP 404。客户端不得直接导航到上传目录。
