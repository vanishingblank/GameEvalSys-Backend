# 作业提交 + AI 辅助评分 — 后端专属实施方案

> 本文仅保留后端实现范围：数据模型、后端 API、BFF 回调、AI 评分触发、异步评分链路与后端阶段清单。
> 前端组件、页面、路由与入口配置请查看同目录的前端专属文档。

> 进度对齐（2026-06-13）
>
> - `project` 作业配置字段已落地到迁移脚本、实体、Mapper 及项目创建/更新流程。
> - 学生端提交主链路已落地：可提交项目列表、我的提交、创建/覆盖提交、历史记录、学生查看最终分数已实现。
> - `submission_record` 与 `submission_score` 建表已存在，但 Java 侧当前仅实际使用 `submission_record`；`submission_score` 仍处于预留状态。
> - 文档中的 `submission_grading_standard` 未单独实现，当前复用现有 `scoring_standard`/`scoring_indicator` 体系承载评分标准。
> - 教师端评分、管理端列表、BFF 回调、AI 触发/状态查询暂未按本方案接口落地。

---

## 1. 数据模型与后端 API

### 1.1 项目表扩展字段

> 在现有 `project` 表上增加作业提交相关字段

| 字段名                    | 类型           | 默认值           | 说明                                                 |
| ------------------------- | -------------- | ---------------- | ---------------------------------------------------- |
| `allow_submission`        | `boolean`      | `false`          | 是否开启该项目的作业提交功能                         |
| `submission_start_date`   | `datetime`     | `null`           | 提交开始时间（可选，默认跟随项目开始时间）           |
| `submission_end_date`     | `datetime`     | `null`           | 提交截止时间（可选，默认跟随项目结束时间）           |
| `submission_file_types`   | `varchar(255)` | `'zip,rar,7z'`   | 允许提交的项目文件类型                               |
| `submission_ppt_types`    | `varchar(255)` | `'ppt,pptx,pdf'` | 允许提交的 PPT 文件类型                              |
| `submission_max_size`     | `bigint`       | `524288000`      | 项目文件最大字节数（默认 500MB）                     |
| `submission_ppt_max_size` | `bigint`       | `104857600`      | PPT 最大字节数（默认 100MB）                         |
| `submission_required`     | `boolean`      | `false`          | 提交是否为必填（设为 true 时，该项目的学生必须提交） |
| `enable_ai_scoring`       | `boolean`      | `false`          | 是否启用 AI 自动评分                                 |
| `enable_resubmit`         | `boolean`      | `true`           | 截止前是否允许学生覆盖重新提交                       |

### 1.2 评分标准表 `submission_grading_standard`

> **新增**。教师为项目上传的评分标准（Rubric），供 AI Agent 和教师评分的依据。

| 字段名               | 类型           | 说明                                                       |
| -------------------- | -------------- | ---------------------------------------------------------- |
| `id`                 | `bigint PK`    | 主键                                                       |
| `project_id`         | `bigint FK`    | 关联项目 ID                                                |
| `title`              | `varchar(200)` | 评分标准标题，如"C++ 游戏作品评分标准 v1"                  |
| `description`        | `text`         | 评分标准说明文字（可选）                                   |
| `file_path`          | `varchar(500)` | 评分标准文件路径（PDF/DOCX/MD，教师上传的原始文件）        |
| `file_hash`          | `varchar(128)` | 文件哈希                                                   |
| `file_original_name` | `varchar(255)` | 原始文件名                                                 |
| `dimensions`         | `json`         | **结构化评分维度**（前端可视化编辑，见下方 JSON 结构详解） |
| `is_active`          | `boolean`      | 是否为当前生效的评分标准                                   |
| `version`            | `int`          | 版本号（支持迭代更新）                                     |
| `created_by`         | `bigint FK`    | 创建人 ID（教师/管理员）                                   |
| `created_at`         | `datetime`     | 创建时间                                                   |
| `updated_at`         | `datetime`     | 更新时间                                                   |

**`dimensions` JSON 结构**（前端可视化配置 + AI 解析用）：

```json
[
  {
    "id": "code_quality",
    "name": "代码质量",
    "description": "代码结构、命名规范、注释、可读性",
    "maxScore": 30,
    "weight": 0.3,
    "aiPrompt": "检查代码是否遵循 C++ 最佳实践：命名规范、模块化、注释充分、无重复代码"
  },
  {
    "id": "functionality",
    "name": "功能完整性",
    "description": "游戏核心功能是否完整实现",
    "maxScore": 35,
    "weight": 0.35,
    "aiPrompt": "评估游戏是否包含所有核心玩法功能，边界情况处理是否完善"
  },
  {
    "id": "innovation",
    "name": "创新性",
    "description": "玩法、实现方式是否有创新",
    "maxScore": 15,
    "weight": 0.15,
    "aiPrompt": "分析项目的创新点：独特的游戏机制、优秀的技术方案或创意设计"
  },
  {
    "id": "presentation",
    "name": "答辩表现",
    "description": "PPT 质量、答辩逻辑",
    "maxScore": 20,
    "weight": 0.2,
    "aiPrompt": "评估 PPT 结构清晰度、逻辑完整性、技术表达准确度"
  }
]
```

> ⚡ 设计说明：`dimensions` 中的 `aiPrompt` 字段是给 AI Agent 的指令提示词，不要展示在学生端。

### 1.3 提交记录表 `submission_record`

> **新增**。存储每次提交。状态改为评分工作流，而非审批流。

| 字段名                | 类型                                            | 说明                                                                              |
| --------------------- | ----------------------------------------------- | --------------------------------------------------------------------------------- |
| `id`                  | `bigint PK`                                     | 主键                                                                              |
| `project_id`          | `bigint FK`                                     | 关联的项目 ID（不可为空）                                                         |
| `user_id`             | `bigint FK`                                     | 提交人 ID                                                                         |
| `project_name`        | `varchar(200)`                                  | 项目名称（冗余，方便列表展示）                                                    |
| `description`         | `text`                                          | 项目描述                                                                          |
| `file_path`           | `varchar(500)`                                  | 项目文件在 BFF/OSS 上的路径                                                       |
| `file_hash`           | `varchar(128)`                                  | 项目文件哈希                                                                      |
| `file_size`           | `bigint`                                        | 项目文件大小                                                                      |
| `file_original_name`  | `varchar(255)`                                  | 项目文件原始文件名                                                                |
| `ppt_path`            | `varchar(500)`                                  | PPT 文件路径                                                                      |
| `ppt_hash`            | `varchar(128)`                                  | PPT 文件哈希                                                                      |
| `ppt_size`            | `bigint`                                        | PPT 文件大小                                                                      |
| `ppt_original_name`   | `varchar(255)`                                  | PPT 文件原始文件名                                                                |
| `status`              | `enum('pending','scoring','scored','returned')` | `pending` 待分配评分 / `scoring` 评分中 / `scored` 已完成 / `returned` 已打回修改 |
| `grading_standard_id` | `bigint FK`                                     | 使用的评分标准 ID（可选，从项目自动关联）                                         |
| `final_score`         | `decimal(5,2)`                                  | 最终得分（教师确认后的分数）                                                      |
| `total_score`         | `decimal(5,2)`                                  | 满分（冗余，从评分标准获取）                                                      |
| `review_comment`      | `text`                                          | 教师评语                                                                          |
| `reviewer_id`         | `bigint FK`                                     | 评分人 ID（教师）                                                                 |
| `reviewed_at`         | `datetime`                                      | 评分完成时间                                                                      |
| `submit_count`        | `int`                                           | 该记录的提交次数（允许覆盖提交时递增）                                            |
| `created_at`          | `datetime`                                      | 提交时间                                                                          |
| `updated_at`          | `datetime`                                      | 更新时间                                                                          |

**唯一约束**：`(project_id, user_id)` — 同一项目每人只能有一条活跃记录（覆盖提交时更新）。

### 1.4 评分结果表 `submission_score`

> **新增**。存储每个提交的评分详情，支持 AI 评分 + 教师评分双轨。

| 字段名                | 类型                   | 说明                                          |
| --------------------- | ---------------------- | --------------------------------------------- |
| `id`                  | `bigint PK`            | 主键                                          |
| `submission_id`       | `bigint FK`            | 关联提交记录 ID                               |
| `grading_standard_id` | `bigint FK`            | 使用的评分标准 ID                             |
| `scorer_type`         | `enum('ai','teacher')` | 评分来源：AI 自动 / 教师人工                  |
| `scorer_id`           | `bigint FK`            | 评分人 ID（AI 评分时可为空或用特殊标记）      |
| `dimension_scores`    | `json`                 | 各维度得分详情（JSON）                        |
| `total_score`         | `decimal(5,2)`         | 该次评分总分                                  |
| `max_score`           | `decimal(5,2)`         | 满分                                          |
| `comment`             | `text`                 | 评分评语                                      |
| `ai_confidence`       | `decimal(3,2)`         | AI 评分置信度（0.00~1.00，人工评分时为 null） |
| `ai_reasoning`        | `text`                 | AI 评分的推理过程/依据（人工评分时为 null）   |
| `overridden_by`       | `bigint FK`            | 若教师覆盖了 AI 评分，记录覆盖人 ID           |
| `overridden_at`       | `datetime`             | 覆盖时间                                      |
| `overridden_reason`   | `varchar(500)`         | 覆盖原因                                      |
| `is_final`            | `boolean`              | 是否为最终确定的分数（`default false`）       |
| `created_at`          | `datetime`             | 评分时间                                      |

**`dimension_scores` JSON 结构**：

```json
[
  {
    "dimensionId": "code_quality",
    "dimensionName": "代码质量",
    "score": 25,
    "maxScore": 30,
    "comment": "命名规范良好，但缺少注释，部分函数过长",
    "aiEvidence": "检测到 3 个函数超过 50 行，2 个类缺少 Javadoc 风格注释"
  },
  {
    "dimensionId": "functionality",
    "dimensionName": "功能完整性",
    "score": 32,
    "maxScore": 35,
    "comment": "核心功能完整，边界情况处理良好",
    "aiEvidence": "通过了 8/10 的功能测试用例，2 个边缘用例失败"
  }
]
```

**评分流程规则**：

```
学生提交 → 触发 AI 评分（如开启）→ teacher 登录查看 AI 评分结果
         → teacher 确认/调整 → 保存最终分
         → 或 teacher 手动从头评分（AI 评分作为参考）
```

### 1.5 后端 API 清单

#### 学生端（Normal）

| 方法   | 路径                                             | 说明                                                                          |
| ------ | ------------------------------------------------ | ----------------------------------------------------------------------------- |
| `GET`  | `/api/v1/submissions/my?projectId={id}`          | 获取当前用户对某项目的提交记录                                                |
| `POST` | `/api/v1/submissions`                            | 创建/覆盖提交（body 传文件路径等元数据，文件已由 BFF 上传完成）               |
| `GET`  | `/api/v1/submissions/my/history?page=&size=`     | 获取当前用户的所有历史提交（分页）                                            |
| `GET`  | `/api/v1/submissions/my/projects`                | 获取当前用户可提交作业的项目列表（allow_submission=true 且当前用户为 normal） |
| `GET`  | `/api/v1/submissions/my/score?submissionId={id}` | 查看自己的评分结果（仅显示最终分数，隐藏 AI 原始推理）                        |

#### 教师端（Teacher / Admin / Scorer）

> 教师/评分员角色负责评分，需要专门的评分工作台。

| 方法   | 路径                                                        | 说明                                                             |
| ------ | ----------------------------------------------------------- | ---------------------------------------------------------------- |
| `GET`  | `/api/v1/submissions/grading-list?projectId=&status=&page=` | 获取待评分/已评分的提交列表                                      |
| `GET`  | `/api/v1/submissions/{id}`                                  | 获取提交详情（包含文件下载链接）                                 |
| `GET`  | `/api/v1/submissions/{id}/ai-score`                         | 获取 AI 对该提交的评分结果（如已生成）                           |
| `POST` | `/api/v1/submissions/{id}/score`                            | 提交教师评分（body: `{ dimensionScores, totalScore, comment }`） |
| `PUT`  | `/api/v1/submissions/{id}/score/finalize`                   | 确认最终分数（教师确认后学生端才能看到）                         |
| `POST` | `/api/v1/submissions/{id}/return`                           | 打回要求学生修改（body: `{ comment }`）                          |
| `GET`  | `/api/v1/submissions/grading-stats?projectId=`              | 评分统计（待评分数、已评分数、平均分、分数分布）                 |

#### 管理端（Admin / Super Admin）

| 方法  | 路径                                                          | 说明                                         |
| ----- | ------------------------------------------------------------- | -------------------------------------------- |
| `GET` | `/api/v1/submissions?projectId=&status=&keyword=&page=&size=` | 获取提交列表（支持按项目、状态、关键词筛选） |
| `GET` | `/api/v1/submissions/stats?projectId=`                        | 提交统计（总数、已评分、待评分、打回数）     |
| `GET` | `/api/v1/submissions/export?projectId=&status=`               | 导出提交列表 + 评分结果（CSV/Excel）         |

#### 评分标准管理

| 方法     | 路径                                       | 说明                               |
| -------- | ------------------------------------------ | ---------------------------------- |
| `GET`    | `/api/v1/grading-standards?projectId={id}` | 获取项目的评分标准列表             |
| `POST`   | `/api/v1/grading-standards`                | 创建评分标准（含 dimensions JSON） |
| `PUT`    | `/api/v1/grading-standards/{id}`           | 更新评分标准                       |
| `POST`   | `/api/v1/grading-standards/{id}/activate`  | 设为当前生效的评分标准             |
| `DELETE` | `/api/v1/grading-standards/{id}`           | 删除评分标准                       |

#### BFF → 后端回调

| 方法   | 路径                           | 说明                                                       |
| ------ | ------------------------------ | ---------------------------------------------------------- |
| `POST` | `/api/v1/submissions/callback` | BFF 文件落地后调用，携带文件元数据（BFF 内部调用，需鉴权） |

#### AI 评分触发（内部/异步）

| 方法   | 路径                                          | 说明                                                    |
| ------ | --------------------------------------------- | ------------------------------------------------------- |
| `POST` | `/api/v1/submissions/{id}/trigger-ai-scoring` | 触发 AI 评分（可提交后自动调用，或管理员手动触发）      |
| `GET`  | `/api/v1/submissions/{id}/ai-scoring-status`  | 查询 AI 评分状态（queued / processing / done / failed） |

> AI 评分设计为异步流程：提交完成后 → 后端发送消息到队列 → AI Agent 消费 → 回调写入 `submission_score`。

---

## 2. AI Agent 自动评分设计（后期实现）

### 2.1 整体架构

```
学生提交完成
     │
     ▼
Java 后端收到 BFF 回调 → submission_record 创建完成
     │
     ▼
提交异步消息到 AI 评分队列（RabbitMQ / Redis Stream）
     │
     ▼
AI Scoring Worker（独立服务或线程）
  ├ 1. 从 submission_record 获取 file_path
  ├ 2. 从 submission_grading_standard 获取 dimensions（含 aiPrompt）
  ├ 3. 下载/读取学生提交的代码文件
  ├ 4. 构造评分 Prompt（包含评分标准 + 代码内容）
  ├ 5. 调用 LLM API 进行评分
  ├ 6. 解析 LLM 返回的结构化结果
  └ 7. 写入 submission_score（scorer_type=ai, is_final=false）
     │
     ▼
教师登录 → 看到 AI 评分参考 → 确认/调整 → 最终评分
```

### 2.2 AI 评分 Prompt 模板（示意）

```
你是 C++ 课程作业评分助手。请根据以下评分标准对学生提交的代码进行评分。

## 评分标准
{grading_standard.description}

## 评分维度
{dimensions JSON 中每个维度的 name + description + maxScore + aiPrompt}

## 学生提交的项目描述
{submission.description}

## 学生代码摘要
{从提交的代码文件中提取的关键结构、函数列表、主要实现}

请严格按照以下 JSON 格式返回评分结果：
{
  "dimensionScores": [
    { "dimensionId": "code_quality", "score": 25, "comment": "...", "evidence": "..." },
    ...
  ],
  "totalScore": 86,
  "summary": "整体评价...",
  "confidence": 0.85,
  "reasoning": "评分推理过程..."
}
```

### 2.3 AI 评分队列设计

| 组件     | 技术选型（建议） | 说明                                  |
| -------- | ---------------- | ------------------------------------- |
| 消息队列 | Redis Stream     | 轻量，与现有 Redis 复用               |
| Worker   | Java + Spring    | 与后端同语言，便于代码复用            |
| LLM 调用 | 可插拔接口       | 支持 OpenAI / Azure OpenAI / 本地模型 |
| 代码解析 | tree-sitter      | 提取代码结构、函数签名、AST 概要      |
| 文件读取 | 直接读磁盘/OSS   | worker 需有 BFF 存储目录的读权限      |

### 2.4 查询 AI 评分状态

学生端和管理端可通过 `GET /api/v1/submissions/{id}/ai-scoring-status` 查询：

```json
{
  "status": "processing", // queued | processing | done | failed
  "queuedAt": "2026-06-10T10:00:00",
  "startedAt": "2026-06-10T10:00:05",
  "completedAt": null,
  "error": null
}
```

---

## 3. 与现有评分体系打通（后续扩展）

一旦作业与项目绑定，后续可自然扩展：

1. **评分打通**：评分工作台（`/scoring`）中增加"作业评分"选项卡，评审员可以在同一界面看到小组答辩打分和作业评分
2. **成绩关联**：作业分 + 答辩分按权重计算最终成绩
3. **通知机制**：学生提交作业后，通知评审团有新提交待评分；AI 评分完成后通知教师确认
4. **查重功能**：对提交的项目文件进行相似度检测（可与 AI 评分流程合并）
5. **通知机制**：提交作业后通知评审员有新提交待审核
6. **查重功能**：对提交的项目文件进行相似度检测

---

## 4. 执行清单

### Phase 1：后端数据层（2-3 天）

- [ ] `project` 表增加 `allow_submission`、`enable_ai_scoring`、`enable_resubmit` 等作业配置字段
- [ ] 创建 `submission_grading_standard` 表（含 `dimensions` JSON 字段）
- [x] 创建 `submission_record` 表（状态改为评分工作流：pending/scoring/scored/returned）
- [x] 创建 `submission_score` 表（含 AI 评分专用字段）
- [x] 实现学生端 API：提交创建/查询/已评分项目列表
- [ ] 实现教师端 API：评分列表/评分提交/AI 评分参考查询
- [ ] 实现管理端 API：提交列表/统计/导出
- [x] 实现评分标准 CRUD API
- [ ] 实现 BFF 回调接口
- [ ] 实现 AI 评分触发/状态查询接口

### Phase 2：BFF 上传网关（1-2 天）

- [ ] 参考 spec 搭建 `upload-bff/` 服务
- [ ] 实现分片上传/校验/合并/回调
- [ ] 对接 Java 后端的回调接口
