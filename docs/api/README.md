# GameEvalSys API 契约

[OpenAPI 快照](openapi.json) · [权限矩阵](../security/rbac-matrix.md) · [后端架构](../../ARCHITECTURE.md) · [更新与校验](#更新与校验)

查请求参数、返回类型和枚举值时，直接打开同版本的 `openapi.json`。下文补充会话、作业状态变化、重试规则和文件下载等跨接口行为。排查失败时请保留响应头中的 [`X-Request-Id`](../operations/observability.md)，不要附带访问令牌、Cookie、签名回执或学生材料。

| 要完成的操作 | 阅读位置 |
| --- | --- |
| 登录、续期、判断业务错误 | [请求与响应](#请求与响应) |
| 导入班级、分组并发布评分任务 | [课堂项目](#课堂项目) |
| 维护互评名单、复核组内分数 | [项目与互评名单](#项目与互评名单) · [截止后复核](#互评截止后的教师复核) |
| 提交项目文件和答辩材料 | [作业提交](#项目答辩材料) |
| 下载附件、查看 AI 参考分、确认最终成绩 | [教师审阅与作业下载](#教师审阅与作业下载) |
| 配置 AI、生成标准、查看统计报告 | [AI 配置](#ai-配置) · [评分标准草稿](#评分标准草稿) · [统计报告](#管理员统计报告) |
| 查在线文档、更新契约 | [访问与安全策略](#访问与安全策略) · [更新与校验](#更新与校验) |

## 请求与响应

文中路径相对后端根地址（本地默认 `http://localhost:8080`）。经前端开发代理时，请在路径前加 `/api/v1`。例如，同一个查询在后端为 `GET /auth/me`，在浏览器中为 `GET /api/v1/auth/me`。

1. `POST /auth/login` 成功后，从 `data.token` 读取访问令牌，保存 `data.sid`。浏览器负责保存 HttpOnly 刷新 Cookie。
2. 业务请求发送 `Authorization: Bearer <accessToken>`。用 `GET /auth/me` 获取当前权限，用 `GET /auth/routes` 获取菜单。
3. 调用 `POST /auth/refresh` 时，JSON 请求体携带 `sid`，同时发送 Cookie。刷新成功后换用新令牌。同一会话应串行刷新，重复使用旧 Cookie 会撤销会话。直连后端时须将 `AUTH_REFRESH_COOKIE_PATH` 调整为 `/auth/refresh`。
4. `POST /auth/logout` 仍需发送访问令牌。服务端撤销会话，客户端清理本地身份与路由缓存。

常规 JSON 响应使用 `{ code, message, data, retryable? }`。先检查 HTTP 状态，再检查业务 `code`。

| 返回 | 客户端处理 |
| --- | --- |
| HTTP 200 或 202，`code=200` | 读取 `data`。受理异步任务后，按对应接口查询状态 |
| HTTP 200，`code=409` | 评分并发冲突且 `retryable=true` 时可重试原请求。名单版本、AI 幂等键冲突等按下文处理 |
| HTTP 200，其他失败码 | 显示业务提示，保留请求 ID |
| HTTP 400、401、403、404 | 分别检查参数、登录状态、权限和资源可用性 |
| HTTP 422、429、503 | AI 接口可能返回内容无效、限额或服务不可用，检查 `data.errorCode` 后处理 |
| HTTP 500，`retryable=false` | 停止自动重试，按请求 ID 排查 |

用十进制字符串传递、比较和缓存 64 位 ID。JavaScript 的 `Number` 可能把相邻大整数舍入成同一个值。分数与分页参数保留数值类型。附件与报表导出按响应的 `Content-Type` 区分文件和 JSON，下载文件名取自 `Content-Disposition`。

## 课堂项目

- `GET /classrooms`、`GET /classrooms/{id}` 查询管理范围内的班级。`POST /classrooms` 新建、`PUT /classrooms/{id}` 替换班级名单，传 `{name,usernames}`。按原值匹配已有的有效学生账号，单个账号不能包含换行。重复和不可用账号会阻止保存。普通管理员管理自己创建的班级，超管可以管理全部班级。班级和用户 ID 返回十进制字符串。
- `POST /projects/classroom` 传 `{publicationKey,project,classroomIds,teams,scoringMode,guestUsernames}`。`project` 提供名称、标准、日期和作业设置。`teams` 每项为 `{name,memberIds}`，所选班级的每位学生恰好在一组。嘉宾用完整的已有账号指定。
- `publicationKey` 使用 8–64 个 ASCII 字母、数字、点、下划线或连字符，区分大小写。发布响应丢失时用同一标识重试。每位教师的标识独立，同一标识返回第一次成功发布的结果。验证失败或事务未提交时可用原标识重试，编辑过的草稿由页面生成新的标识。
- `TEACHER` 由创建老师和嘉宾评分。`PEER` 和 `BOTH` 让学生评其他组，嘉宾可评全部组。`BOTH` 开启独立的作业提交与教师终评，互评统计沿用项目评分记录。发布时一次写入分组、名单及评分资格，普通编辑保留当次分组和成员。
- 新班级项目的作业提交依据发布时的学生快照。发布老师和超管可管理该项目及教师作业评阅。学生与嘉宾凭项目分配获取评分任务。旧 `POST /projects` 继续支持评审团入口。
- 部署时先应用 V12 并升级全部后端，再上线前端。需要回退旧后端时，先暂停已发布班级项目的作业和评分流量，保留 V12 数据。旧后端缺少新班级范围校验。

## 项目与互评名单

管理员编辑项目时使用 `GET /projects/{projectId}/groups?management=true` 获取全部作品组。个人评分使用默认视图，兼任管理员也须排除本组。

管理员读写 `/projects/{projectId}/peer-roster`。GET 返回 `enabled`、`editable`、字符串 `revision`（未启用为 `"0"`）、作品组和项目评分人。PUT 携带原版本、读取时的全部作品组 ID 数组 `groupIds` 和完整 `members`，每项为 `{userId,groupId,reviewOnly}`。分组时传项目内组 ID 和 false，仅评审时传 null 和 true。成员的 `available=false` 表示账号已停用或删除。此时不可启用，缺失分配、重复或额外成员也均拒绝。业务码 409 时请重新读取当前版本及可编辑状态。

## 项目答辩材料

先用 `GET /submissions/my/projects` 读取项目要求。创建或更新项目时，`submissionPptMode` 控制答辩材料，创建缺省为 `REQUIRED`，更新省略时保留原值。`submissionRequired` 单独控制整份作业是否必交。

| `submissionPptMode` | 项目文件 | 答辩材料 |
| --- | --- | --- |
| `REQUIRED` | 必交 | 必交 |
| `OPTIONAL` | 必交 | 可整组省略 |
| `DISABLED` | 必交 | 必须省略 |

1. 通过前端仓库的 `upload-bff` 上传各文件，等待网关签发回执。此时尚未创建作业记录。
2. 向 `POST /submissions` 发送 [`SubmissionCreateDTO`](../../src/main/java/com/eval/gameeval/models/DTO/Submission/SubmissionCreateDTO.java) 对应的 JSON。必填 `projectId`、`fileReceipt`、`filePath`、`fileHash`、`fileSize`、`fileOriginalName`。提交答辩材料时加上 `pptReceipt`、`pptPath`、`pptHash`、`pptSize`、`pptOriginalName`。后端以签名回执为准。
3. 允许重交时，本次提交会替换整份作业，重置评审状态。未附答辩材料会清除原附件引用。`POST /submissions/callback` 仅兼容必交模式下已有完整记录的同文件通知，不能替换附件。

## 教师审阅与作业下载

`admin` 和 `super_admin` 可审阅项目作业，`scorer` 限已分配的项目。下表中的路径均相对 `/submissions`。

| 操作 | 方法与路径 | 结果 |
| --- | --- | --- |
| 筛选作业 | `GET /grading-list`、`GET /grading-stats` | 列表按页附加当前版本的 `aiSummary`，含任务状态、短评、总分、满分、置信度和失败码。无匹配任务时省略。学生提交历史不返回摘要 |
| 审阅详情 | `GET /{submissionId}`、`GET /{submissionId}/ai-score` | 无任务或版本不符时，AI 查询返回空数据。匹配任务返回状态，`READY` 时提供参考分与依据 |
| 暂存 | `POST /{submissionId}/score` | 记录教师草稿，学生看不到草稿。已确认的作业如需改分，直接重新确认 |
| 确认 | `PUT /{submissionId}/score/finalize` | 写入最终分、评审人、评语和确认时间。学生通过 `GET /my/score` 携带 `submissionId` 查看 |
| 打回 | `POST /{submissionId}/return` | 状态变为 `returned`，清除最终分，可附评语 |

暂存和确认都需要提交 [`SubmissionScoreRequest`](../../src/main/java/com/eval/gameeval/models/DTO/Submission/SubmissionScoreRequest.java)。`totalScore` 必填，范围从 0 到标准满分，最多保留两位小数。可附 `comment` 和 `dimensionScores`。AI 返回的指标按标准排序，含 `categoryId`、`categoryName`、`categoryDescription`、`description` 和 `rubricLevels`。新评分保留当时标准，旧评分按指标 ID 补充可查的现行元数据。

**下载附件**使用 `GET /submissions/{submissionId}/files/{fileType}`，类型为 `project` 或 `ppt`。普通用户仅可下载本人文件，教师和评审沿用上述审阅权限。成功返回 `application/octet-stream`。类型无效返回 HTTP 400，未登录返回 401，无权限、文件缺失或完整性校验失败返回 404。客户端不要直接访问上传目录或存储桶。文件由后端从[本地目录或私有 S3 桶](../../deploy/rustfs/README.md)读取，关闭 AI 后下载仍需相应存储配置。

## AI 配置

`GET /ai/capabilities` 按当前用户和服务端配置返回可用能力。配额余量以实际请求为准。只有 `super_admin` 可以通过 `GET /admin/ai-settings` 和 `PUT /admin/ai-settings` 读取和保存运行配置。API Key 只写不读，留空表示保留。开关、预算、模型与后台线程的生效规则见 [AI 部署说明](../../deploy/README.md#ai-评分辅助)。

## 评分标准草稿

- `GET /ai/capabilities` 返回的 `data.rubricDraft` 只有在管理员角色且后端配置完整时才为 true。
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

## 访问与安全策略

离线查看 [OpenAPI 快照](openapi.json) 无需启动应用。在线文档默认开启，以下入口均受 [Spring Security](../../src/main/java/com/eval/gameeval/config/SecurityConfig.java) 保护，需以 `super_admin` 身份发送 Bearer 令牌。仅在浏览器地址栏打开链接通常不会附带授权头。

| 请求 | 未认证 | 其他已认证角色 | `super_admin` |
|---|---|---|---|
| `/v3/api-docs`、`/v3/api-docs/swagger-config`、`/v3/api-docs.yaml` | 401 | 403 | 200 |
| `/swagger-ui.html` | 401 | 403 | 302 → `/swagger-ui/index.html` |
| `/swagger-ui/index.html` | 404 或 401 | 403 | 200 |

[单机 Compose](../../deploy/docker-single/docker-compose.yml) 和 [LXC 后端 Compose](../../deploy/lxc-multi-ct/ct-backend/docker-compose.yml) 均已透传 `OPENAPI_ENABLED`。不需要在线文档时，在对应的 `.env` 中设置 `OPENAPI_ENABLED=false` 并重建后端容器。此时 springdoc 停止注册文档与 UI，超级管理员访问相关入口也会收到 404。其他角色的请求仍可能被安全过滤器提前拒绝。

## 更新与校验

在仓库根目录运行 [导出脚本](../../scripts/export-openapi.sh)。默认运行器使用 Docker 启动或复用隔离 MariaDB 与 Redis。仅检查时请明确传入 `--check`，并确保未设置 `OPENAPI_UPDATE=true`。省略参数会更新快照。

```bash
# 只校验本地快照与访问控制
./scripts/export-openapi.sh --check

# 接口有意变更时，重新生成并审阅差异
./scripts/export-openapi.sh --update
git diff -- docs/api/openapi.json
```

已按[开发说明](../../README.md)准备好 JDK 17、隔离测试库和 Redis 时，可以直接使用 Maven Wrapper 运行测试。自定义测试运行器可通过 `TEST_RUNNER` 指定。

```bash
./mvnw -B -ntp test -Dtest=OpenApiContractTest,OpenApiDisabledTest
```

[OpenApiConfig](../../src/main/java/com/eval/gameeval/config/OpenApiConfig.java) 定义版本信息、全局 `bearerAuth` 和响应约定。springdoc 根据 Spring MVC 映射、Bean Validation 注解与 Jackson 模型生成契约。不要手改 JSON。

- [OpenApiContractTest](../../src/test/java/com/eval/gameeval/openapi/OpenApiContractTest.java) 遍历所有业务 Controller 的路径和 HTTP 方法，检查契约覆盖、安全方案、敏感信息与访问控制。比较前移除环境相关的 `servers`，对对象键以及 `tags`、`parameters`、`required`、`security` 等数组排序。
- [OpenApiDisabledTest](../../src/test/java/com/eval/gameeval/openapi/OpenApiDisabledTest.java) 检查关闭文档后超级管理员收到 404。
- 更新模式：`-Dopenapi.update=true`（或环境变量 `OPENAPI_UPDATE=true`，脚本使用前者；Maven CLI 的 `-D` 会传递给 surefire 测试 JVM）时，`OpenApiContractTest` 在通过基本结构与安全断言后写入快照并跳过比较。
- 快照路径：默认 `docs/api/openapi.json`（从工作目录向上查找含 `pom.xml` 与 `docs/` 的仓库根）；可用 `-Dopenapi.snapshot=<path>` / `OPENAPI_SNAPSHOT=<path>` 覆写。容器化运行器把仓库挂载为 `/app`，相对路径写入即落到宿主工作树。
- 校验模式：测试解析快照并按同一规则规范化后与当前生成结果逐字符比较；不一致时失败信息列出新增/删除的 `paths`、`components.schemas`、各路径新增/删除的 HTTP 操作以及 `info` 变化，并提示运行 `./scripts/export-openapi.sh`。
- 可重复生成：同一版本连续请求 `/v3/api-docs` 两次规范化结果必须一致（`openApiDocumentIsStableAcrossRequests`）。
- CI：`.github/workflows/ci.yml` 的 `./mvnw -B -ntp clean verify` 会自动执行 `OpenApiContractTest` 与 `OpenApiDisabledTest`（与其他集成测试一样使用 CI 的 MariaDB 11.4 + Redis 7 服务容器，无需额外步骤或外部服务）。契约变更未更新快照时 CI 失败；开发者本地运行脚本更新快照并随 PR 提交。
- 修改 API 的推荐流程：改 Controller/DTO/VO/注解 → 运行 `./scripts/export-openapi.sh` → 审查 `git diff docs/api/openapi.json`（确认新增/删除/字段变更符合预期）→ `clean verify` 全绿 → 在 PR 中说明契约变更与兼容性影响。

## 版本化与兼容策略

- 契约快照与代码同仓库、同 PR 评审、同版本发布；`info.version` 取 `app.version`（默认 `0.0.1-SNAPSHOT`，可由 `APP_VERSION` 注入），不引入独立的 API 版本号或 URL 版本前缀（当前 API 仍为单版本，不重设 REST 路径）。
- 兼容性判断以快照 diff 为准：新增路径/可选字段/新增枚举值通常向后兼容；删除/重命名路径、方法、响应字段、修改必填性或类型属于破坏性变更，必须在 PR 中标注并同步前端、Postman/历史文档与发布说明。
- 测试仅比对快照与后端代码。前端类型及调用方兼容性需单独验证。

## 契约边界

- **权限和错误**。契约描述全局 Bearer 认证以及登录、刷新例外。角色要求、项目归属和部分错误响应未逐接口建模，详见[权限矩阵](../security/rbac-matrix.md)与相应 Service。
- **文件和事件流**。统计导出支持 XLSX，部分接口也支持 CSV。AI 报告可导出 DOCX、PDF。二进制文件的字段与文件名以实际响应为准。`GET /admin/monitor/stream` 声明为 `text/event-stream`，没有逐事件建模。
- **验证范围**。契约测试使用 MockMvc、隔离 MariaDB 和 Redis。真实反向代理的静态资源、HTTPS、重定向以及客户端类型生成需另行验证。CI 未接入独立 OpenAPI 校验器。
- **升级**。版本见 [pom.xml](../../pom.xml) 和[依赖审计记录](../dependencies/dependency-audit-2026-12-23.md)。升级 Spring Boot 或 springdoc 时重新生成并审阅快照，特别留意 schema 名、operationId、字段类型和排序变化。
