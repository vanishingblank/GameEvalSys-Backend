# 作业 ZIP 取证与评分落地计划

## 目标与边界

解决大项目包按压缩顺序读取导致报告和业务源码缺失的问题。主验收样本为 940 个文件的实训包。旧版 12,000 字符只容纳了 PR 模板、CI 配置和部分代理说明，Word 报告在第 939 个文件。验收时只在本地处理该样本，自动化用合成作业。

保持原上传与文件回执校验、评分 API、教师确认、学生可见范围、队列租约、费用上限和数据库结构。保留原始 ZIP，不落盘展开，不执行项目、构建脚本或学生提供的配置。此轮不做 OCR、递归解包、跨作业向量库、多轮自主调用、线上部署或历史成绩回刷。现场答辩表现由教师核实。

## 方案比较

| 现成能力 | 本轮取舍 |
| --- | --- |
| [JDK ZipFile](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/zip/ZipFile.html)、[POI XWPF](https://poi.apache.org/apidocs/4.1/org/apache/poi/xwpf/usermodel/XWPFDocument.html)、PDFBox | 直接使用现有依赖，先看目录，再按需读流。Word 按正文次序读段落和表格。 |
| [Repomix](https://repomix.com/guide/configuration) | 借鉴源文件筛选与降噪。筛选规则由服务端控制，不启动 Node 或采用 ZIP 内的配置。 |
| [LangChain4j](https://docs.langchain4j.dev/tutorials/rag/) 与 [Spring AI](https://docs.spring.io/spring-ai/reference/rag/index.html) | 复用分块、检索、重排、合并的流程设计。单次提交的语料规模有界，直接复用现有模型客户端、用量账本和 JSON 校验。 |
| [Lucene BM25](https://lucene.apache.org/core/9_12_1/core/org/apache/lucene/search/similarities/BM25Similarity.html) | 作为相关性排序的参考。先用内存关键词检索，后续用教师标注意见衡量召回，再决定是否需要独立索引。 |

## 交付与验收（L 档）

- [ ] 1. 在 `SubmissionContentExtractor` 和 `SubmissionArchive` 中校验与筛选。合成 ZIP 把长干扰文件、依赖和超大条目排在报告之前，验证仍能取到正文、表格与源码。异常、超限、身份字段及重复路径不能污染其他证据。保留单条 5 MiB、累计 25 MiB、实读 250 个条目的限制。
- [ ] 2. 在 `SubmissionEvidence` 中做按指标分块检索与去重。验证长报告末段可召回，报告、源码和说明都有空间，缺一类时能让给其他材料。ZIP 最多 12,000 字符，合并答辩材料最多 20,000 字符。实际入选来源可计数，部分读取必须披露。
- [ ] 3. `SubmissionGradeWorker` 传递评分标准，`AiSubmissionGrader` 检查模型引用，`SubmissionGradeJobs` 更新提示版本。验证伪造来源被拒绝、证据不足可明确说明、原有单文件任务兼容、判断说明能显示真实覆盖。正常一次调用，已知用量的完整无效结果最多一次修复。
- [ ] 4. 运行上述模块对应单测及 `AiSubmissionGradingIntegrationTest`，执行 `./scripts/run-backend-tests.sh clean verify`、模板离线抽检与独立审查。核实原始输入到模型请求、教师参考分和最终分隔离。记录未实测的边界。

## 发布与回退

上线前在隔离环境用合成材料复核引用与限额，停止受理并排空旧版本排队及运行中的作业任务，所有工作节点使用同一提示版本。版本不符的任务会被既有租约检查拒绝。历史已完成记录继续按原版本展示。异常时关闭作业 AI 评分，保留人工评分，等待外呼结算后回退后端版本，核对未结算用量，不自动补发。

复核重点包括材料类别实际覆盖、报告后段命中、无依据输出、耗时与教师改分原因。编号校验只能证明片段已提供给模型，教师仍须核对评价是否与片段内容相符。文件大小限制也无法完全隔离解析复杂 Office/PDF 的内存开销，扩大解析规模前应评估隔离解析进程。
