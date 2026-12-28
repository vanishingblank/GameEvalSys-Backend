# GameEvalSys 业务流程与代码入口

[本地启动](../README.md#快速开始) · [接口契约](api/README.md) · [权限矩阵](security/rbac-matrix.md) · [完整架构](../ARCHITECTURE.md)

先区分两种分数。**项目评分**记录某位评审员对一个小组的评价，**作业评分**记录教师对某次提交的评阅。两者都按项目标准展示指标，查询入口、保存时机和对学生可见的结果各自独立。

## 一次请求经过哪些环节

```mermaid
flowchart LR
    Web["浏览器"] --> Proxy["Vite 或 Nginx"]
    Proxy -->|业务请求| API["Spring Boot"]
    Proxy -->|上传文件| BFF["upload-bff"]
    BFF -->|写入| Files["本地目录或私有桶"]
    API -->|只读| Files
    API -->|业务记录| DB[("MariaDB")]
    API -->|会话和缓存| Cache[("Redis")]
```

1. [AuthController](../src/main/java/com/eval/gameeval/controller/AuthController.java) 处理登录、刷新与登出。[AuthSessionStore](../src/main/java/com/eval/gameeval/security/AuthSessionStore.java) 在 Redis 维护会话和撤销状态。清空 Redis 会导致用户重新登录。
2. [TokenAuthenticationFilter](../src/main/java/com/eval/gameeval/interceptor/TokenAuthenticationFilter.java) 校验令牌、Redis 会话和数据库里的用户状态。角色以当前数据库记录为准。仅持有一个未过期的 JWT 仍可能收到 401。
3. [SecurityConfig](../src/main/java/com/eval/gameeval/config/SecurityConfig.java) 按路径和方法限定角色。Service 继续核对项目分配、当前用户和资源归属。菜单可见性不能替代接口授权。
4. [Controller](../src/main/java/com/eval/gameeval/controller) 接收参数，[Service](../src/main/java/com/eval/gameeval/service/impl) 执行业务规则，[Mapper](../src/main/java/com/eval/gameeval/mapper) 读写 MariaDB。常规 JSON 响应需同时判断 HTTP 状态和业务码。下载、导出和监控事件流有各自的响应格式。

## 小组评审与学生互评

### 班级项目

1. 老师用已有学生账号建班。班级名单供以后选人，项目发布时复制当次学生和分组。
2. 老师选班、分作品组、选择评分方式和评分时段。发布前预览每组最多可收到多少评分。已有账号的嘉宾可以参加本次项目评分。教师与学生分别使用自己账号。
3. 项目、学生快照、作品组和评分任务同一次提交生效。互评学生评本组以外的作品。已发布项目保留当次分组和评分名单，随后编辑班级只影响以后发布的项目。作业仍按学生账号登记，教师作业终评分和互评分各自保存。
4. 老师管理自己发布的班级项目，超管可协助处理。学生作业列表和正式提交按发布快照授权。评分嘉宾按本项目的评分任务活动，教师评阅和最终分继续由发布老师或超管负责。

旧评审团项目沿用其创建入口及既有名单。课堂入口的 API 和升级顺序见[课堂项目契约](api/README.md#课堂项目)。

| 环节 | 业务规则 | 代码入口 |
| --- | --- | --- |
| 设计标准 | 按分类组织指标，每个指标可配置分档。AI 生成的草稿需人工确认后保存 | [ScoringStandardServiceImpl](../src/main/java/com/eval/gameeval/service/impl/ScoringStandardServiceImpl.java) |
| 分配评审 | 给项目关联小组和评分人。启用互评时，在首次评分前保存完整名单。互评成员不能给本组打分 | [ProjectServiceImpl](../src/main/java/com/eval/gameeval/service/impl/ProjectServiceImpl.java) · [PeerRosterServiceImpl](../src/main/java/com/eval/gameeval/service/impl/PeerRosterServiceImpl.java) |
| 提交评分 | 校验项目、评审资格和全部指标。拒绝漏项、重复、越界或超过两位有效小数的分数。服务端用 `BigDecimal` 汇总 | [ScoringRecordServiceImpl](../src/main/java/com/eval/gameeval/service/impl/ScoringRecordServiceImpl.java) |
| 查看统计 | 评分事务提交后触发缓存失效和异步汇总。刚保存的明细和统计页可能短暂不同步 | [统计一致性与排查](operations/statistics-consistency.md) |
| 截止后复核 | 管理员按小组查看互评情况，可主动发起 AI 辅助复核 | [PeerReviewService](../src/main/java/com/eval/gameeval/service/impl/PeerReviewService.java) |

同一项目、同一小组、同一评分人的评分写入同一条主记录。排查重复提交时，先确认这三个标识，再核对响应中的 `code` 和 `retryable`。项目状态同时受时间窗口、数据库事件和应用调度影响，排查提前结束后状态变化时需核对 `end_date`。

## 作业提交与教师评分

1. **上传附件**　项目文件必交，答辩材料按项目设置为必交、选交或不收取。浏览器把每个文件交给前端仓库的上传网关，取得签名回执。
2. **登记提交**　浏览器调用 `POST /submissions`。[SubmissionServiceImpl](../src/main/java/com/eval/gameeval/service/impl/SubmissionServiceImpl.java) 检查提交时段和覆盖规则，[FileReceiptVerifier](../src/main/java/com/eval/gameeval/security/FileReceiptVerifier.java) 校验回执。允许重交时，本次完整材料替换旧引用，提交次数增加，评审状态重置。提交次数不代表旧附件仍可逐版下载。
3. **读取材料**　[SubmissionStorage](../src/main/java/com/eval/gameeval/service/submission/SubmissionStorage.java) 为授权下载和 AI 提取提供同一套文件读取与完整性检查。排查下载失败时，先核对提交归属和版本，再核对[目录挂载或对象存储配置](../deploy/rustfs/README.md)。
4. **生成参考分**　启用相关功能后，[SubmissionGradeJobs](../src/main/java/com/eval/gameeval/service/submission/SubmissionGradeJobs.java) 在提交事务完成后登记任务。后台按当前提交版本计算参考分。材料提取或模型调用失败时，教师仍可手工评分。
5. **确认成绩**　[SubmissionGradingServiceImpl](../src/main/java/com/eval/gameeval/service/impl/SubmissionGradingServiceImpl.java) 区分草稿、确认和打回。学生查询 `GET /submissions/my/score` 时只能看到本人已确认的成绩。具体字段见[教师审阅与作业下载](api/README.md#教师审阅与作业下载)。

## 遇到问题从哪里查

| 现象 | 检查顺序 |
| --- | --- |
| 无法登录或菜单为空 | [初始化账号](../README.md#快速开始) → `/auth/me` → `/auth/routes` → [角色权限](security/rbac-matrix.md) |
| 服务启动后表或菜单缺失 | [Flyway 迁移记录](operations/database-migration.md) → [安装脚本一致性](../deploy/shared/mariadb/README.md) |
| 评分已提交但统计没变化 | [请求 ID 与日志](operations/observability.md) → [摘要重建与缓存](operations/statistics-consistency.md) |
| 修改 AI 环境变量后配置未生效 | [配置来源与生效条件](../deploy/README.md#ai-评分辅助) → 超级管理员「AI 配置」中的已保存设置 |
