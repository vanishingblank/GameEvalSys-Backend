# 后端依赖审计与分批升级评估（G04-B / Issue #34）

- 审计基线日期：2026-12-23（Asia/Shanghai）；文档修订日期：2026-12-24（补充批次 1a 已实施状态、当前依赖树与残余风险复核；本次修订仅更新文档与依赖树快照，未改 `pom.xml`/业务代码）。
- 基线范围：`pom.xml` 升级前版本（B01/B07 及 B02–B05 合入后；Spring Boot 3.2.5，Flyway 11.8.2）。审计期间 `pom.xml` 于 2026-12-23 20:10 被并行任务更新（相对基线仅注释/Flyway 说明等 15 行新增，23 个直接依赖及版本与基线依赖树一致）；升级前基线依赖树生成于 19:44，已核对关键坐标未变。
- **批次 1a 已实施（本 PR，commit `c44a85d`）**：`pom.xml` 已从 Boot 3.2.5 升至 **3.2.12**，并覆盖 `<tomcat.version>10.1.63</tomcat.version>`、`<mariadb.version>3.3.7</mariadb.version>`、`<netty.version>4.1.137.Final</netty.version>`、`<jackson-bom.version>2.18.13</jackson-bom.version>`、`<lombok.version>1.18.36</lombok.version>`。当前实际解析：Spring Boot 3.2.12 / Spring Framework 6.1.15 / Security 6.2.8 / Tomcat 10.1.63 / Jackson 2.18.13 / MariaDB Connector/J 3.3.7 / Netty 4.1.137.Final / Lombok 1.18.36；Logback 1.4.14、Flyway 11.8.2 等未变（以当前依赖树为准）。验证：CI run `51360796428`（`workflow_dispatch`，head `c44a85d`，2026-12-23）BUILD SUCCESS，`Tests run: 189, Failures: 0, Errors: 0, Skipped: 0`，覆盖门禁通过。
- 口径与阅读导引：§1 表格同时列出“升级前基线（Boot 3.2.5）”与“批 1a 后（当前 pom）”；**§2 与 §2.1–§2.3 是升级前基线（Boot 3.2.5）的 OSV 实测与 P0 判定依据**；**§2.4 是批 1a 后（当前 pom）在同一 85 坐标口径下的实测残余**；§3 为候选栈评估（口径与 §2 不同，不可直接相减）；§4 的批 1a 已按实际实施回填，批 1b/2/3 仍为待实施建议。
- 结论（升级前基线）：**依赖栈整体已 EOL**；OSV 实测 85 个坐标共 **122 个唯一公告（13 critical / 45 high / 48 moderate / 16 low）**；P0-B1–P0-B5 为升级前判定依据。
- 结论（批 1a 后，当前 pom）：同一 85 坐标口径 OSV 复测为 **42 个唯一公告（2 critical / 12 high / 19 moderate / 9 low）**；Tomcat/Jackson/MariaDB/Netty 相关坐标已归零，但 **Boot 3.2 仍 EOL，Spring 6.1.15 / Security 6.2.8 / Logback 1.4.14 仍有残余**（见 §2.4）。本批仅止血、不能作为最终态，仍按批 1b（Boot 3.5.16 桥接）→ 批 2（Boot 4.2.1 目标）推进。
- 依赖树：见 [dependency-tree.txt](./dependency-tree.txt)（**当前 pom** 快照：容器 Maven `dependency:tree` 于 2026-12-24 01:02（Asia/Shanghai）重新生成，142 行）；升级前基线树见 PR 初版提交 `c44a85d`（`git show c44a85d:docs/dependencies/dependency-tree.txt`，OSV 基线统计基于该坐标集）。
- 基线原始数据：`/root/gameeval-sys/.work/dep-audit/`（`osv-backend-all.json`、`osv-backend-summary.json`、`osv-candidates.json`、`candidate-osv.log`、`meta/`、`boot-poms/`）；批 1a 复核沿用同一 OSV 口径（见 §2.4 与 §8）。

## 1. 维护状态与版本基线（2026-12-23 实测；批 1a 列于 2026-12-24 复核）

生命周期数据来源：<https://endoflife.date/api/spring-boot.json>、`spring-framework.json`、`tomcat.json`、`mariadb.json`、`mysql.json`；版本数据来源：Maven Central `maven-metadata.xml` 与各版本 `spring-boot-dependencies` BOM。

| 组件 | 升级前基线（Boot 3.2.5） | 批 1a 后（当前 pom） | 当前线最新 | 全局最新稳定 | 支持状态 |
|---|---|---|---|---|---|
| Spring Boot | 3.2.5 | **3.2.12** | 3.2.12 | 4.2.1 | **3.2 EOL 2024-12-31**；3.3 EOL 2025-06-30；3.4 EOL 2025-12-31；3.5 EOL 2026-06-30；4.0 EOL 2026-12-31；4.1 EOL 2027-07-31；4.2 EOL 2027-12-31 |
| Spring Framework | 6.1.6 | 6.1.15 | 6.1.21 | 7.1.1 | **6.1 EOL 2025-06-30**；6.2 EOL 2026-06-30；7.0 EOL 2027-07-31；7.1 EOL 2027-12-31 |
| Spring Security | 6.2.4 | 6.2.8 | 6.2.8 | 7.2.1 | 6.2 随 Boot 3.2 EOL；受支持分支 6.5.x/7.x |
| Tomcat embed | 10.1.20 | 10.1.63（属性覆盖） | 10.1.63 | 11.0.30 | 10.1 仍受支持（EOL=false）；11.0 当前线 |
| Jackson | 2.15.4 | 2.18.13（属性覆盖） | 2.15.4 | 3.1.9（Jackson 3）/2.21.10（2.x） | **2.15 已 EOL**（2.15 无 2026 修复）；批 1a 升至 2.18.13 后核心坐标 OSV 0，但仍非最新，后续随批 1b 升 2.21.10 / 批 2 升 Jackson 3 |
| MariaDB Connector/J | 3.3.3 | 3.3.7（属性覆盖） | 3.3.7 | 4.0.0 | 3.3 较旧；3.5.11 为 Boot 4.2 托管版本 |
| MySQL Connector/J | 8.3.0 | 8.3.0 | — | 26.10.0 | 项目未使用（见 §6） |
| Flyway | 11.8.2（B07 覆盖） | 11.8.2 | 11.20.3 | 13.15.0 | 11.x 可用；OSV 0；保持不动（Boot 4.2 托管 12.11.0） |
| Netty | 4.1.109.Final | 4.1.137.Final（属性覆盖） | 4.1.137.Final | 4.2.22.Final | 4.1 线仍受支持（需≥4.1.137 清理已知漏洞）；批 1a 已满足 |
| Logback | 1.4.14 | 1.4.14 | 1.5.38（1.5 线） | 1.6.8 | 1.4 线已停止维护；批 1a 未升，残余见 §2.4 |
| MyBatis | 3.5.14 | 3.5.14 | 3.5.20 | 3.6.0 | 维护中 |
| MyBatis-Plus | 3.5.5 | 3.5.5 | 3.5.19 | 3.5.19 | 维护中；Boot 3 应用 `mybatis-plus-spring-boot3-starter`，Boot 4 有 `...-boot4-starter` |
| MyBatis Spring Boot Starter | 3.0.3 | 3.0.3 | 3.0.5 | 4.1.0（Boot 4） | 与 MyBatis-Plus 重复（见 §6） |
| Hutool | 5.8.22 | 5.8.22 | 5.8.48 | 5.8.48 | 维护中；OSV 0 |
| Apache POI | 4.1.2 | 4.1.2 | 5.5.1（5.x） | 6.0.1 | **4.x 已 EOL**（4.1.2 为 2020 年版本）；批 1a 未升 |
| jjwt | 0.11.5 | 0.11.5 | 0.12.7（0.12 线） | 0.13.0 | 0.11.x 已停更；0.12.6+ 修复 CVE-2024-31033 |
| Lombok | 1.18.30 | 1.18.36（属性覆盖） | 1.18.48 | 1.18.48 | Boot 3.2.12 托管 1.18.36；JDK 17 可用 |
| JaCoCo | 0.8.11 | 0.8.11 | 0.8.16 | 0.8.16 | 可用；非安全项 |
| ip2region | 3.3.7 | 3.3.7 | 3.3.8 | 3.3.8 | 小版本更新 |
| Node/Java 运行时 | Java 17（`java.version=17`） | Java 17（未变） | — | — | Spring Boot 4.2 官方要求 **Java 17–27**（<https://docs.spring.io/spring-boot/system-requirements.html>）；Java 17 可承载 4.2.1 |

> 升级前基线关键事实：Boot 3.2.5 的托管版本为 Spring 6.1.6 / Security 6.2.4 / Tomcat 10.1.20 / Jackson 2.15.4 / Netty 4.1.109 / Logback 1.4.14。**即使只升到 3.2.12 BOM，仍为 EOL 栈**，且 Jackson 仍 2.15.4、Security 仍 6.2.8、MariaDB 仍 3.3.3、Tomcat 仍 10.1.33。
>
> 批 1a 后（当前 pom）：Boot 3.2.12 + 属性覆盖，实际解析为 Spring 6.1.15 / Security 6.2.8 / Tomcat 10.1.63 / Jackson 2.18.13 / MariaDB 3.3.7 / Netty 4.1.137.Final / Lombok 1.18.36 / Logback 1.4.14 / Flyway 11.8.2；Boot 3.2.12 还带来 micrometer 1.12.13、reactor 3.6.12、slf4j 2.0.16、JUnit 5.10.5、byte-buddy 1.14.19 等补丁版本（完整列表见 [dependency-tree.txt](./dependency-tree.txt)）。**Boot 3.2 已于 2024-12-31 EOL，本批仍属 EOL 栈止血。**

## 2. OSV 安全审计（升级前基线：Boot 3.2.5，实测）

> 口径：§2 与 §2.1–§2.3 均为**升级前基线**（Boot 3.2.5 解析版本）的审计结果与 P0 判定依据，保留以说明升级动因；**批 1a 后（当前 pom）的实测残余见 §2.4**。

- 查询方式：`POST https://api.osv.dev/v1/query`，`{"package":{"name":"<groupId:artifactId>","ecosystem":"Maven"},"version":"<ver>"}`；2026-12-23 实测（85 个坐标，0 个查询失败）。严重级别取 OSV/GHSA `database_specific.severity`（未逐项换算 CVSS）。
- 升级前基线关键结果（按 Maven 坐标，Boot 3.2.5 解析版本）：

| 坐标@版本 | OSV 命中数 | 主要级别 | 备注 |
|---|---:|---|---|
| `org.apache.tomcat.embed:tomcat-embed-core@10.1.20` | 39 | 7 critical / 14 high / … | 多数与未使用特性相关（见 §2.3） |
| `org.springframework:spring-webmvc@6.1.6` | 15 | 1 critical / 2 high / … | critical 为 XsltView（未使用）；余见下 |
| `com.fasterxml.jackson.core:jackson-databind@2.15.4` | 12 | 4 high / … | 2.15 线无修复版本 |
| `org.mariadb.jdbc:mariadb-java-client@3.3.3` | 9 | 0 critical / 0 high | 均在 3.3.5–3.3.7 修复 |
| `ch.qos.logback:logback-core@1.4.14` | 6 | 0 critical / 0 high | 1.5.19+ 修复 |
| `io.netty:netty-handler@4.1.109.Final` | 6 | 1 critical / 4 high | 4.1.137 修复；TLS 相关居多 |
| `org.apache.commons:commons-compress@1.19` | 5 | 4 high | 随 POI 传递；仅 zip 解析触发 |
| `org.springframework:spring-web@6.1.6` | 4 | 0 critical / 1 high | 见 §2.2 |
| `org.springframework:spring-expression@6.1.6` | 3 | 1 high | SpEL，需不可信表达式 |
| `org.springframework.security:spring-security-web@6.2.4` | 3 | 1 critical / 1 high(同级 crypto) | 见 §2.2 |
| `com.fasterxml.jackson.core:jackson-core@2.15.4` | 3 | 2 high | 解析器 DoS（见 P0） |
| `io.netty:netty-codec@4.1.109.Final` | 3 | 2 high | bzip2/lz4 解压场景 |
| `org.springframework.security:spring-security-core@6.2.4` | 1 | moderate | CVE-2024-38827 |
| `org.springframework.security:spring-security-crypto@6.2.4` | 1 | high | CVE-2025-22228（BCrypt） |
| `org.springframework.boot:spring-boot@3.2.5` | 1 | high | CVE-2025-22235（EndpointRequest，未使用） |
| `org.springframework.boot:spring-boot-starter-actuator@3.2.5` | 1 | high | CVE-2026-22733（CF Actuator，未使用） |
| `org.apache.poi:poi-ooxml@4.1.2` | 1 | moderate | CVE-2025-31672（OOXML 解析；项目只写不读） |
| `io.netty:netty-common@4.1.109.Final` | 2 | moderate | Windows DoS |
| `org.springframework.data:spring-data-commons@3.2.5` | 2 | moderate | projection / Sort 解析；项目未用 Repository |
| `org.apache.logging.log4j:log4j-api@2.21.1` | 1 | moderate | MapMessage JSON；项目走 SLF4J，未直接用 |
| `net.minidev:json-smart@2.5.1` | 1 | high | **test scope**（json-path） |
| `org.springframework:spring-context@6.1.6` | 2 | 1 moderate / 1 low | DataBinder 大小写 |
| 其余坐标（hutool、jjwt、flyway、lombok、mybatis(-plus)、jsqlparser、HikariCP、Lettuce、SnakeYAML、Spring Security 其余、MySQL 驱动等） | 0 | — | 见 §5 未查询/未命中说明 |

### 2.1 P0：升级前基线已确认影响本项目（建议立即处置；批 1a 后状态见 §2.4）

> 说明：未构造漏洞 PoC；以下“已确认”指 **依赖版本受影响 + 项目代码/配置确有对应触发路径**。整体根因是 Boot 3.2.5 / Spring 6.1.6 运行时栈已 EOL。

| 编号 | 风险 | 证据与触发条件 | 处置建议 |
|---|---|---|---|
| **P0-B1** | **EOL 运行时栈，且存在未认证可达的 Jackson 解析器 DoS** | `jackson-core@2.15.4` / `jackson-databind@2.15.4`：CVE-2026-89425（`_reportInvalidToken` 缺 `maxErrorTokenLength`，unbounded StringBuilder）、CVE-2026-91777（quadratic forward-reference）、CVE-2026-91776（保留未知 raw type ID）等 high；所有 `@RequestBody` 入口（含 `POST /auth/login`，permitAll）都会经过 Jackson 解析；2.15 线**无修复版本**（修复在 2.18.11+/2.21.7+） | 立即缓解：网关/容器限制请求体大小与速率（Tomcat `max-http-form-post-size` 不覆盖 JSON，需前置限流）；根治：Jackson ≥2.18.11/2.21.7（见批 1a/1b/2） |
| **P0-B2** | **Spring Security 6.2.4 存在多个已知问题，其中 BCrypt 截断在代码路径上可确认** | CVE-2025-22228（high）：`BCryptPasswordEncoder.matches` 对 >72 字节密码仅比较前 72 字节；`LoginRequestDTO.password` 为 `@Size(min=6,max=100)`，`UserCreateDTO`/改密接口无上限，项目使用 `BCryptPasswordEncoder`。利用需已知前 72 字节，属条件型。CVE-2024-38827（moderate）在 6.2.4 未修复（6.2.8 修复）。另 CVE-2026-22732（critical，OSV 区间 6.0.0–6.3.10 含 6.2.x；Spring 官方列出受支持分支 6.3+，项目未自定义 `.headers(...)`）**需进一步验证** | 代码层限制密码 ≤72 字节（UTF-8 字节数，不只是字符数）作为即时缓解；升级到 Security 6.5.11（Boot 3.5.16）或 7.2.1（Boot 4.2.1） |
| **P0-B3** | **MariaDB Connector/J 3.3.3 在 `useSSL=false` 配置下存在凭据泄露风险** | CVE-2026-55856/55857/55858（cleartext password / insufficiently protected credentials，moderate）等在 3.3.5 修复；CVE-2026-119210/119276/119279/119281 等在 3.3.7 修复。项目 `application.yml`/模板默认 `useSSL=false`；当前 compose 仅将 DB 端口绑定 `127.0.0.1`（单机）或容器内网（LXC），风险受网络边界约束 | 升 3.3.7（最小）或随 Boot 升 3.5.11；条件允许时启用 DB TLS（`sslMode`） |
| **P0-B4** | **Redis Jackson default typing 与 TypeValidator 绕过公告叠加（需 Redis 写权限）** | `RedisConfig` 使用 `activateDefaultTypingAsProperty(BasicPolymorphicTypeValidator, NON_FINAL, "@class")`；`jackson-databind 2.15.4` 命中 CVE-2026-54512（generic type parameter bypass，high）、CVE-2026-54513（array subtype allowlist bypass，high）等；`GenericJackson2JsonRedisSerializer` 会反序列化 Redis 中的 `@class` | Redis 已有密码且端口未发布，应保持网络隔离/ACL；升级 Jackson（或 Boot 4.2 的 Jackson 3）；不要把不可信输入写入该序列化路径 |
| **P0-B5** | **Tomcat 10.1.20 请求走私/DoS 风险需结合反代链路确认** | CVE-2026-24880（HTTP request/response smuggling via invalid chunk extension；GHSA high，Tomcat 自评 Low）：前置反代需允许 chunk extension 中出现 CRLF 才可触发；当前 compose 直接暴露 `${BACKEND_PORT}:8080`，若前置 nginx/网关需核对其版本与解析行为。**不是无条件可复现** | 覆盖 `tomcat.version=10.1.63`（OSV 0）；核对反代与 Tomcat 的请求边界解析；限制请求体/超时 |

> 未发现“未认证 RCE”级别的确定证据；`XsltView`、`WebFlux+Jetty`、`multipart smuggling`、`SpEL` 等 critical/high 公告均有明确前提，本项目当前不满足（见 §2.3）。

### 2.2 需进一步验证（升级前基线发现；批 1a 后状态见 §2.4）

| 公告 | 影响 | 验证点 |
|---|---|---|
| CVE-2026-22732（critical，Security 6.2.4 命中，6.2.8 仍命中） | 默认懒写响应头时，应用自定义缓存/响应头可能导致 Security 头未写出 | 项目未显式 `.headers(...)`；需确认默认 `HeaderWriterFilter` 与导出/SSE 响应组合是否触发；6.5.9+/7.0.4 修复，批 1b（Security 6.5.11）或批 2（7.2.1）解决 |
| CVE-2024-38827（moderate，Security 6.2.4） | `toLowerCase/toUpperCase` 的 Locale 差异影响授权比较 | 项目仅用固定常量 `ROLE_admin`/`ROLE_super_admin` 与 `.requestMatchers`；未发现大小写/土耳其语 locale 路径；升 6.2.8 即修复（批 1a 已升至 6.2.8，当前不再命中） |
| CVE-2026-22735（low，Spring 6.1.6/6.1.15 命中）/ CVE-2026-47890（critical，候选 Spring 6.2.19 命中，未出现在 6.1.6/6.1.15 的 OSV 结果） | SSE 流损坏 / view fragments | 项目 `SystemMonitorServiceImpl` 使用 `SseEmitter`；CVE-2026-47890 明确要求 **view fragments** 渲染，项目发送 JSON 事件 → 倾向不受影响；CVE-2026-22735 触发条件公告未细述，需实测并发/长连接场景 |
| CVE-2026-24880（Tomcat smuggling） | 见 P0-B5 | 核对部署是否位于 nginx/网关之后；反代是否允许 chunk extension CRLF |
| CVE-2026-47838（Security X.509，moderate） | X.509 客户端证书用户冒充 | 项目 JWT 无 X.509 → 不受影响（可归类为不适用） |
| Netty TLS 系列（CVE-2026-75595 等） | SNI/TLS 校验绕过 | 项目 Redis 未启用 TLS（`redis` 明文 + `requirepass`）；若未来启用 Redis TLS 需先升 Netty≥4.1.137 |
| Logback 1.4.14（CVE-2025-11226 等） | 配置文件/序列化数据处理导致 RCE/注入 | 需确认是否存在攻击者可写 logback 配置/日志文件/反序列化入口；当前未见；随 Boot 4.2（Logback 1.6.8）解决 |

### 2.3 不适用项（已核对；适用于 §2 基线与 §2.4 批 1a 后坐标）

- **XsltView**（CVE-2026-47884，critical）：项目为 REST/JSON API，无 XSLT/JSP/模板视图。
- **Spring MVC static resources / versioned resources / RFD / multipart**：无 `static/public/templates` 目录、未注册 `ResourceHandler`/`RouterFunctions`；无 multipart 端点（未发现 `MultipartFile`/`@RequestPart`）；`Content-Disposition` 由 `response.setHeader` 手工拼接 + `URLEncoder` 编码，未用 `ContentDisposition.Builder`；`CVE-2025-41234` 条件不满足。
- **Spring 方法级安全**（CVE-2025-41249）：未使用 `@EnableMethodSecurity`/`@PreAuthorize`，权限由 `SecurityConfig` URL 规则控制。
- **Spring WebFlux / Jetty**（CVE-2024-38821、CVE-2026-47889）：项目仅 Servlet/Tomcat。
- **SpEL**（CVE-2026-41850/41852/41851）：无用户可控表达式求值入口。
- **Actuator CloudFoundry / EndpointRequest**（CVE-2026-22733、CVE-2025-22235）：非 CloudFoundry 部署；未使用 `EndpointRequest`；Actuator 仅 `/actuator/**` 且要求 `ROLE_super_admin`。
- **Tomcat 未使用特性**：默认 servlet 写入/partial PUT（CVE-2025-24813）、JSP TOCTOU（CVE-2024-50379/56337）、DIGEST/FORM 认证（CVE-2026-43512/65905/68525）、RewriteValve（CVE-2026-118028/53404）、WebDAV（CVE-2026-41284）、HTTP/2（CVE-2025-53506/2024-34750/2026-41293，`server.http2` 未启用）、WebSocket（CVE-2026-42498）、AJP（CVE-2026-43514）、容器 security-constraint（CVE-2026-43515/55956）、CGI（CVE-2025-46701）、JsonAccessLogValve（CVE-2026-34483）、Windows 安装器（CVE-2025-49124）。其余公告部分依赖具体容器配置，未逐项 PoC；**升 Tomcat 10.1.63 后全部归零**。
- **POI / commons-compress**：项目只用 Hutool `ExcelWriter` 写出 Excel，未读取用户上传的 OOXML/压缩包；CVE-2025-31672、commons-compress 解析类公告当前不可达（仍建议升级，见 §4）。
- **log4j-api / json-smart / spring-data-commons**：log4j 仅桥接且项目用 SLF4J；json-smart 仅在 test scope；无 Spring Data Repository/Projection。
- **Hutool 5.8.22**：OSV 查询 0。公开公告显示 5.8.22 已包含 JSONArray 越界/`putByPath` 修复（GHSA-rxgf-r843-g53h、GHSA-7p8c-crfr-q93p 等，OSV 当前未索引/未命中）；升级 5.8.48 为维护性更新。
- **jjwt 0.11.5**：OSV Maven 查询 0；但 **CVE-2024-31033**（OSV 仅 GIT range：≤0.12.5，CVSS 6.8，厂商有争议）影响 0.11.5，修复 0.12.6+；项目 `Keys.hmacShaKeyFor(secret.getBytes(UTF_8))` + HS256，默认占位密钥需在生产替换（部署文档已要求 ≥32 字节强随机）。升级需迁移 API（`parserBuilder`→`parser().verifyWith(...)`、`setSigningKey`→`verifyWith`、`parseClaimsJws`→`parseSignedClaims`、`getBody`→`getPayload`）。
- **Flyway 11.8.2**：OSV 0；B07 为 MariaDB 11.4 支持而覆盖；本次保持不动。

### 2.4 批次 1a 后残余（当前 pom 实测，2026-12-24 复核）

- 复核口径：沿用 §2 的同一组 85 个 `groupId:artifactId` 坐标（`jacoco-maven-plugin` 为构建插件，保持 0.8.11；其余取当前 [dependency-tree.txt](./dependency-tree.txt) 的解析版本），于 2026-12-24 通过 `POST https://api.osv.dev/v1/querybatch` 重查；严重级别仍取 `database_specific.severity`。基线 85 坐标复算为 122 个唯一公告（13/45/48/16），与 §2 一致，口径可比。
- 汇总：**42 个唯一公告（2 critical / 12 high / 19 moderate / 9 low）**，较升级前基线 122 个减少 80 个。已归零的主要坐标：`tomcat-embed-core@10.1.63`（39→0）、`jackson-databind@2.18.13`（12→0）、`jackson-core@2.18.13`（3→0）、`mariadb-java-client@3.3.7`（9→0）、`netty-handler@4.1.137.Final`（6→0）、`netty-common`（2→0）、`netty-codec`（3→0）、`spring-security-core@6.2.8`（1→0）、`spring-context`（2→1）、`spring-web`（4→2）、`spring-webmvc`（15→13）。
- 批 1a 后仍有命中的坐标（当前解析版本，按当前 OSV 结果）：

| 坐标@版本 | OSV 命中数 | 级别分布 | 说明 / 当前判定 |
|---|---:|---|---|
| `org.springframework:spring-webmvc@6.1.15` | 13 | 1 critical / 2 high / 8 moderate / 2 low | critical 为 XsltView（CVE-2026-47884，不适用）；high 为 CVE-2026-41845（JavaScriptUtils XSS）、CVE-2026-41842（versioned resources DoS）；其余为静态资源/JSP/脚本视图/multipart/重定向等（§2.3 已核对不适用或倾向不适用，见下） |
| `ch.qos.logback:logback-core@1.4.14` | 6 | 2 moderate / 4 low | 批 1a 未升级；随批 1b/2 升 1.5.38/1.6.8；当前未见攻击者可写 logback 配置/日志文件/反序列化入口（§2.2） |
| `org.apache.commons:commons-compress@1.19` | 5 | 4 high / 1 moderate | 随 POI 4.1.2 传递；项目只写 Excel、不读用户 OOXML/压缩包（§2.3）；建议按批 3 升 POI 消除 |
| `org.springframework:spring-expression@6.1.15` | 3 | 1 high / 1 moderate / 1 low | CVE-2026-41850/41851/41852（SpEL），无用户可控表达式求值入口（§2.3） |
| `org.springframework:spring-web@6.1.15` | 2 | 2 moderate | CVE-2026-59281（EscapedErrors XSS，项目无服务端 HTML/表单视图，倾向不适用）、CVE-2025-41234（RFD，§2.3） |
| `org.springframework:spring-core@6.1.15` | 2 | 1 high / 1 low | CVE-2025-41249（方法级安全注解；未使用 `@EnableMethodSecurity`/`@PreAuthorize`，§2.3）、CVE-2026-41848（AntPathMatcher DoS） |
| `org.springframework.security:spring-security-web@6.2.8` | 2 | 1 critical / 1 moderate | critical CVE-2026-22732（Security 响应头，**需验证**，§2.2）；moderate CVE-2026-47838（X.509，不适用，§2.3） |
| `org.springframework.data:spring-data-commons@3.2.12` | 2 | 2 moderate | CVE-2026-41721/41711（projection/Sort DoS）；未用 Spring Data Repository/Projection |
| `org.springframework.boot:spring-boot@3.2.12` | 1 | 1 high | CVE-2025-22235（EndpointRequest，未使用，§2.3） |
| `org.springframework.boot:spring-boot-starter-actuator@3.2.12` | 1 | 1 high | CVE-2026-22733（CF Actuator，未使用，§2.3） |
| `org.springframework.security:spring-security-crypto@6.2.8` | 1 | 1 high | CVE-2025-22228（BCrypt >72 字节截断；**当前仍受影响**，6.2.10 修复，批 1b 随 Security 6.5.11 解决；代码侧字节限制未做，见 P0-B2） |
| `org.apache.poi:poi-ooxml@4.1.2` | 1 | 1 moderate | CVE-2025-31672（OOXML 解析；项目只写不读） |
| `org.apache.logging.log4j:log4j-api@2.21.1` | 1 | 1 moderate | CVE-2026-49844（MapMessage JSON 非有限浮点；项目走 SLF4J，未直接用） |
| `net.minidev:json-smart@2.5.1` | 1 | 1 high | **test scope**（json-path），不进入运行时 |
| `org.springframework:spring-context@6.1.15` | 1 | 1 low | CVE-2025-22233（DataBinder 大小写） |

- 残余 critical/high 逐项处置（仅列当前仍命中的）：
  - **CVE-2026-47884**（critical，Spring 6.1.15）：XsltView 路径限制问题；项目为 REST/JSON API、无 XSLT/JSP/模板视图（§2.3），不适用；随批 1b/2 升 Spring 6.2.19/7.1.1 消除。
  - **CVE-2026-22732**（critical，Security 6.2.8）：与本项目 `SecurityFilterChain`/响应头组合是否触发仍属**待验证**；修复在 6.5.9+/7.0.4，批 1b（Security 6.5.11）或批 2（7.2.1）解决。
  - **CVE-2025-22228**（high，Security 6.2.8）：BCrypt >72 字节仍受影响；批 1a 未改代码，需按 P0-B2 在代码/校验层按 UTF-8 字节数限制 ≤72，或随批 1b 升 Security 6.5.11（含修复）。
  - **CVE-2026-41845 / CVE-2026-41842**（high，Spring 6.1.15）：分别涉及 `JavaScriptUtils.javaScriptEscape()` XSS 与 versioned resources DoS；项目为 REST/JSON API，未使用服务端视图/静态资源/versioned resource 映射（§2.3），**倾向不适用**，未做 PoC；随批 1b/2 升 Spring 6.2.19/7.1.1 消除。
  - **CVE-2026-22733 / CVE-2025-22235**（high，Boot 3.2.12）：Actuator CloudFoundry / EndpointRequest，项目均未使用（§2.3）。
  - **CVE-2025-41249**（high，Spring 6.1.15）：方法级安全注解检测，项目未使用 `@EnableMethodSecurity`/`@PreAuthorize`（§2.3）。
  - **CVE-2026-41850**（high，Spring 6.1.15，SpEL）：算法级 DoS，需不可信表达式求值；项目无用户可控 SpEL 入口（§2.3），同组 41851/41852 分别为 moderate/low。
  - **CVE-2021-35515 / CVE-2021-35516 / CVE-2021-35517 / CVE-2021-36090**（high，commons-compress 1.19，随 POI）：项目只写 Excel、不读用户 OOXML/压缩包（§2.3）；建议按批 3 升 POI 消除。
  - **CVE-2024-57699**（high，json-smart 2.5.1，**test scope**）：不进入运行时。
  - 其余 moderate/low 中，Spring MVC 的静态资源/versioned resources/JSP/脚本视图/multipart 类公告沿用 §2.3 的“未使用对应特性”判断；`CVE-2025-41242`（MVC 路径穿越，需非合规 Servlet 容器条件）与 `CVE-2026-41844`（open redirect）等未单独做 PoC，随批 1b/2 升 Spring 6.2.19/7.1.1 消除。
- 对 §2.1 P0 的批 1a 后状态：
  - **P0-B1（Jackson 解析器 DoS）**：已随 Jackson 2.18.13 修复（`jackson-databind`/`jackson-core` OSV 0；CVE-2026-89425/91777/91776 不再命中）；建议保留网关/容器请求体限流作为纵深防御。
  - **P0-B2（BCrypt 截断 / Security 残余）**：Security 升至 6.2.8 后 CVE-2024-38827 已消除；CVE-2025-22228 仍需 6.2.10+、CVE-2026-22732 需 6.5.9+/7.0.4，**均未随批 1a 解决**；代码侧密码 ≤72 字节（UTF-8）限制未做，仍为残余风险。
  - **P0-B3（MariaDB 凭据泄露）**：已升 MariaDB Connector/J 3.3.7，OSV 0；`useSSL=false` 部署配置与启用 DB TLS 的建议仍属运维/配置层待办。
  - **P0-B4（Redis Jackson default typing）**：Jackson 2.18.13 已消除对应 databind 公告；`RedisConfig` 的 default typing 与 Redis 写权限边界仍需保持网络隔离/ACL，不要把不可信输入写入该序列化路径。
  - **P0-B5（Tomcat 请求走私/DoS）**：已升 Tomcat 10.1.63，OSV 0；反代/容器请求边界核查仍建议保留。
- 复核结论：批 1a 已将可被扫描器直接命中的 Tomcat/Jackson/MariaDB/Netty 主要公告清零，但 **Boot 3.2 EOL 与 Spring 6.1.15 / Security 6.2.8 / Logback 1.4.14 残余仍在**；P0-B2（BCrypt 72 字节与 CVE-2026-22732）和 P0-B3/B5 的部署层核查仍需在批 1b/2 及运维侧闭环。

## 3. 候选升级栈 OSV 对比（评估时点测算；口径与 §2 不同）

> 口径：本表为升级前评估阶段对候选栈的测算（按各栈关键组件坐标去重，**未叠加**批 1a 的属性覆盖；与 §2/§2.4 的 85 坐标全集口径不同，数值不可直接相减），未在本次修订中重算。批 1a 实际实施后的残余以 §2.4 为准（同一 85 坐标口径：**42** 个唯一公告）。

| 栈 | 版本来源 | 已查坐标唯一公告数 | 说明 |
|---|---|---:|---|
| 升级前基线 Boot 3.2.5 | 基线 BOM | **93**（13 critical / 33 high / 34 moderate / 13 low） | 见 §2 |
| Boot 3.2.12（仅 BOM，未叠加批 1a 覆盖） | 3.2.12 BOM：Spring 6.1.15 / Security 6.2.8 / Tomcat 10.1.33 / Jackson 2.15.4 / MariaDB 3.3.3 / Netty 4.1.115 / Logback 1.4.14 | **88**（12 critical / 29 high / 34 moderate / 13 low） | EOL 未变；Jackson/MariaDB/Logback 未升级；仍不安全；批 1a 实际叠加覆盖后的残余见 §2.4 |
| Boot 3.5.16 | 3.5.16 BOM：Spring 6.2.19 / Security 6.5.11 / Tomcat 10.1.55 / Jackson 2.21.4 / MariaDB 3.5.8 / Netty 4.1.135 / Logback 1.5.34 | **32**（9 critical / 6 high / 15 moderate / 2 low） | Security/Logback/Boot clean；Tomcat/Jackson/MariaDB/Netty 需覆盖到 10.1.63/2.21.10/3.5.11/4.1.137；Spring 6.2.19 剩 4 项（见下） |
| Boot 4.0.11 | Spring 7.0.12 / Security 7.0.10 / Tomcat 11.0.30 | 0 | 4.0 EOL 2026-12-31（仅 8 天），不建议新落地 |
| Boot 4.1.4 | Spring 7.0.12 / Security 7.1.4 / Tomcat 11.0.30 | 0 | EOL 2027-07-31；可作为备选 |
| **Boot 4.2.1** | Spring 7.1.1 / Security 7.2.1 / Tomcat 11.0.30 / Jackson 3.1.9 + Jackson 2.21.9 / MariaDB 3.5.11 / Netty 4.2.22 / Logback 1.6.8 / Flyway 12.11.0 | **0**（已查全部核心坐标） | 当前线，EOL 2027-12-31；**Java 17 兼容** |

- 3.5.16 覆盖后残余 Spring 6.2.19 公告：CVE-2026-47884（XsltView，不适用）、CVE-2026-47890（SSE view fragments，不适用）、CVE-2026-47889（WebFlux+Jetty，不适用）、CVE-2026-59281（EscapedErrors，不适用）。
- 4.2.1 额外核验：`spring-data-redis 4.2.1`、`spring-data-commons 4.2.1`、`lettuce 7.8.0.RELEASE`、`hibernate-validator 9.2.0.Final`、`tomcat-embed-el 11.0.30`、`HikariCP 7.1.0`、`snakeyaml 2.7`、`logback-classic 1.6.8` 均 OSV 0。
- 候选栈方面：`org.mariadb.jdbc:mariadb-java-client` 3.3.7/3.4.5/3.5.11、`org.apache.tomcat.embed:tomcat-embed-core` 10.1.63/11.0.30、`spring-security-web` 6.5.11/7.2.1、`spring-webmvc` 7.1.1、`jackson-databind` 2.18.13/2.21.10、`netty-handler` 4.1.137/4.2.22、`logback-core` 1.5.38/1.6.8、`poi-ooxml` 5.5.1/6.0.1、`hutool-all` 5.8.48、`flyway-core` 12.11.0、`mybatis-plus` 3.5.19、`jjwt` 0.12.7/0.13.0 均 OSV 0。

## 4. 升级批次建议

> 原则：不一次性跨多个大版本；每批一次提交、可独立回滚；禁止未经评估的 major；每批都跑隔离测试并保留回滚 commit。测试基线：`./scripts/run-backend-tests.sh clean verify`（隔离 MariaDB 11.4 + Redis 7；当前 189 tests）；CI 等价命令 `./mvnw -B -ntp clean verify`。本机无 JDK，需用容器（helper：`.work/run-be-tests.sh`）。

### 批 1a：最小止血（已实施；本 PR commit `c44a85d`）

> 状态：**已实施并验证**（2026-12-23）；2026-12-24 文档修订仅补充实施状态、当前依赖树与 OSV 复核，未再改 `pom.xml`/业务代码。

- `spring-boot-starter-parent` 3.2.5 → **3.2.12**（3.2 最后补丁；3.2.12 已在 3.2 线修复部分 CVE，但不解决 EOL）。
- 已落地的属性覆盖（`pom.xml` `<properties>`）：
  - `<tomcat.version>10.1.63</tomcat.version>`（OSV 0；同 10.1 线）
  - `<mariadb.version>3.3.7</mariadb.version>`（OSV 0；同 3.3 线）
  - `<netty.version>4.1.137.Final</netty.version>`（OSV 0；同 4.1 线）
  - `<jackson-bom.version>2.18.13</jackson-bom.version>`（OSV 0；Spring 6.1.15 + Jackson 2.18.13 组合已通过 189 项测试含集成测试）
  - `<lombok.version>1.18.36</lombok.version>`（与 3.2.12 对齐）
- 实际解析版本（当前依赖树）：Spring Boot 3.2.12 / Spring 6.1.15 / Security 6.2.8 / Tomcat 10.1.63 / Jackson 2.18.13 / MariaDB 3.3.7 / Netty 4.1.137.Final / Lombok 1.18.36 / Logback 1.4.14 / Flyway 11.8.2；Boot 3.2.12 同时带来 micrometer 1.12.13、reactor 3.6.12、slf4j 2.0.16、JUnit 5.10.5 等补丁版本。
- 本批未做（保留后续批次）：登录/创建/改密校验密码 UTF-8 字节数 ≤72；`mysql-connector-j` 按 `AGENTS.md` 保留为兼容依赖，本批不动；`mybatis-spring-boot-starter` 重复问题见 §6（先验证再决定，不在本批盲删）；Boot 3.5.16 桥接、Boot 4.2.1 目标、未用依赖清理。
- 实际残余（同一 85 坐标口径，2026-12-24 复核）：**42 个唯一公告（2 critical / 12 high / 19 moderate / 9 low）**，详见 §2.4；其中 `spring-webmvc@6.1.15` 13 项（含 XsltView 等不适用项）、Security 6.2.8 共 3 项（`spring-security-web` 2 + `spring-security-crypto` 1）；**仍 EOL**，不能作为最终态。
- 已执行验证：
  - CI run `51360796428`（`workflow_dispatch`，head `c44a85d`，2026-12-23）：`BUILD SUCCESS`；`Tests run: 189, Failures: 0, Errors: 0, Skipped: 0`；`All coverage checks have been met`；CI 步骤含 `./deploy/shared/mariadb/check-schema-sync.sh`、隔离测试库初始化、`./mvnw -B -ntp clean verify`。
  - 提交记录（隔离环境）：`clean verify` 行覆盖 57.80%、指令覆盖 59.63%、83 个分析类，BUILD SUCCESS；与 CI 结果一致。
  - 本次修订重跑依赖树：`REPO_DIR=/root/gameeval-sys/.work/fix/backend-b05 /root/gameeval-sys/.work/run-be-tests.sh dependency:tree -DoutputFile=/app/docs/dependencies/dependency-tree.txt` → BUILD SUCCESS（142 行，与当前 pom 一致）。
  ```bash
  # 仓库脚本（CI 等价）
  ./scripts/run-backend-tests.sh clean verify
  # 或本地容器 helper
  REPO_DIR=<隔离 worktree 路径> /root/gameeval-sys/.work/run-be-tests.sh clean verify
  ```
  重点回归：登录/刷新/登出（JWT、BCrypt、Cookie）、RBAC 矩阵、评分创建/并发/事务、统计导出（Excel/CSV 含中文文件名）、系统监控 SSE、Flyway 启动迁移（空库 + 已有库 baseline）。
- 回滚：`git revert <commit>`；无 schema 变更，回滚无需数据库操作；若已发布镜像，回滚到上一 tag。

### 批 1b：桥接批次（推荐，1–2 天；P0/P1 过渡）

目标：离开 Boot 3.2 EOL 线，修复 Security/Jackson/Tomcat/MariaDB/Netty/Logback 的当前问题；作为 4.2 迁移前的稳定基线（3.5 已于 2026-06-30 EOL，**只作桥接**）。

- `spring-boot-starter-parent` 3.2.12 → **3.5.16**（托管 Spring 6.2.19 / Security 6.5.11 / Tomcat 10.1.55 / Jackson 2.21.4 / MariaDB 3.5.8 / Netty 4.1.135 / Logback 1.5.34 / Lombok 1.18.46 / Hikari 6.3.3）。
- 属性覆盖：`tomcat.version=10.1.63`、`jackson-bom.version=2.21.10`、`mariadb.version=3.5.11`、`netty.version=4.1.137.Final`；`flyway.version=11.8.2` 保持不变（B07；Boot 3.5 托管 11.7.2）。
- 依赖调整：
  - `mybatis-plus-boot-starter:3.5.5` → **`mybatis-plus-spring-boot3-starter:3.5.19`**（Boot 3 专用，POM 对齐 Boot 3.5.9 / mybatis-spring 3.0.6；OSV 0）。
  - `mybatis-spring-boot-starter:3.0.3` 与 MP autoconfig 重复且存在 bean 竞争（见 §6）；本批先验证 MyBatis-Plus autoconfig 确实生效，再移除 plain starter。`com.mysql:mysql-connector-j` 按 `AGENTS.md` 声明保留为兼容依赖，不删除；若保留，版本随 Boot BOM 升级。
  - `cn.hutool:hutool-all` 5.8.22 → **5.8.48**；`org.apache.poi:poi-ooxml` 4.1.2 → **5.5.1**（见批 3 风险说明；若 Excel 导出回归失败，拆出本批单独处理）。
  - `io.jsonwebtoken:*` 0.11.5 → **0.12.7**（需同步代码迁移：见 §2.3；若时间不足可拆到批 2，CVE 严重度中/有争议）。
  - `org.lionsoul:ip2region` 3.3.7 → 3.3.8；`jacoco-maven-plugin` 0.8.11 → 0.8.16。
- 预期 OSV 残余（已查坐标）：仅 Spring 6.2.19 的 4 项（均不适用，见 §3）；Security/Jackson/Tomcat/MariaDB/Netty/Logback/Boot 均为 0。
- 风险：Boot 3.2→3.5 有少量自动配置/默认行为变更（Hikari 6.x、Lettuce 6.6、Jackson 2.21、Security 6.5）；POI 5.x 与 Hutool `ExcelWriter` 二进制兼容性需实测（Hutool 5.8.48 仍按 POI 4.1.2 编译）；MyBatis-Plus 3.5.19 行为变化需跑评分/分页/逻辑删除回归；Flyway 11.8.2 与 Boot 3.5 组合已验证范围需实测。
- 验证：同上 `clean verify` + 手工检查 Excel 导出打开无损坏、SSE 监控、登录/评分/导出/统计；`mvn dependency:tree` 确认无重复/冲突；`mvn dependency:list` 确认 Jackson/Netty/Tomcat 实际解析版本为覆盖值。
- 回滚：建议单独分支/commit；`git revert` 恢复 pom 与代码；Flyway 11.8.2 未变，无 schema 回滚；若 POI 5 / MP 3.5.19 单独失败，拆出回退对应依赖。

### 批 2：目标批次（Boot 4.2.1，2027 Q1 前；高工作量）

目标：落到受支持版本线（EOL 2027-12-31），且 OSV 已查坐标为 0。官方要求 Java 17–27，**Java 17 可保留**。

- `spring-boot-starter-parent` 3.5.16 → **4.2.1**（Spring 7.1.1 / Security 7.2.1 / Tomcat 11.0.30 / Jackson 3.1.9 + Jackson 2 BOM 2.21.9 / MariaDB 3.5.11 / Netty 4.2.22 / Logback 1.6.8 / Flyway 12.11.0 / Hikari 7.1.0 / Lettuce 7.8.0 / SnakeYAML 2.7）。
- 需评估并修改的迁移点（依据 Spring Boot 4.0 Migration Guide 与 BOM/POM 实测）：
  1. **Jackson 3**：默认 `tools.jackson`；注解仍为 `com.fasterxml.jackson.annotation`。项目 `RedisConfig` 使用 Jackson 2 `ObjectMapper`/`BasicPolymorphicTypeValidator`/`GenericJackson2JsonRedisSerializer`；Spring Data Redis 4.2.1 仍提供 `GenericJackson2JsonRedisSerializer`，且 Boot 4.2 仍管理 Jackson 2.21.9。可选：短期加 `spring-boot-jackson2`（Boot 4 提供、已标注停止支持）并显式引入 Jackson 2；或迁移到 Jackson 3（`tools.jackson.databind` + `GenericJacksonJsonRedisSerializer`）。`jjwt-jackson` 仍依赖 Jackson 2，需与上述策略一致。
  2. **Starter 重命名/模块化**：`spring-boot-starter-aop` → **`spring-boot-starter-aspectj`**（4.2.1 BOM 已无 aop starter；`LogAspect` 使用 AspectJ，需要该 starter）；Flyway 改为 **`spring-boot-starter-flyway`**（BOM 4.2.1 托管 Flyway 12.11.0；需重新验证 MariaDB 11.4 迁移；`flyway.version=11.8.2` 覆盖是否仍兼容需 spike）；`spring-boot-starter-web` 仍存在，也可改用 `spring-boot-starter-webmvc`；测试按需 `spring-boot-starter-test` / `spring-boot-starter-test-classic` / `spring-boot-starter-webmvc-test`。
  3. **Security 7**：现有 `SecurityFilterChain` lambda DSL 基本保留；需回归 `requestMatchers`、`hasAnyAuthority`、`addFilterBefore`、`AuthenticationEntryPoint`、`AccessDeniedHandler`、无状态会话。`RestAuthenticationEntryPoint` 等实现类需编译验证。
  4. **测试代码**：`@SpringBootTest` 在 Boot 4 不再默认提供 MockMvc（当前测试已使用 `@AutoConfigureMockMvc`，但需确认包路径/对应测试 starter）；2 个测试使用 `Jackson2ObjectMapperBuilder`，需迁移到 Jackson 3/显式 Jackson 2；JUnit/Mockito 版本随 Boot 升级。
  5. **MyBatis-Plus**：`mybatis-plus-spring-boot4-starter:3.5.19`（POM 对齐 Boot 4.1.0、mybatis-spring 4.1.0）；如仍用 plain MyBatis，则 `mybatis-spring-boot-starter:4.1.0`（Boot 4.1.0）。移除 Boot 2 的 `mybatis-plus-boot-starter`。
  6. **POI / Hutool / jjwt**：POI 升 5.5.1 或 6.0.1（6.x 要求 Java 11+，Java 17 可）；与 Hutool 5.8.48 的兼容性需回归 Excel 导出；jjwt 升 0.13.0（或 0.12.7）并完成 API 迁移；Hutool 5.8.48 保持。
  7. **配置**：Hikari/Lettuce 默认值变化、`spring.data.redis.lettuce.client-options.protocol-version` 等属性名需按 Boot 4.2 文档核对；Actuator 端点/健康检查路径回归。
- 验证：
  ```bash
  ./scripts/run-backend-tests.sh clean verify
  ./.work/run-be-tests.sh dependency:tree -DoutputFile=/app/docs/dependencies/dependency-tree-4.2.txt
  ```
  回归重点：认证/刷新/会话/权限矩阵、评分写入与并发/事务、统计与 Excel/CSV 导出、系统监控 SSE、Actuator 健康检查、Flyway 空库与已有库升级（MariaDB 11.4）、Redis 读写（含 `@class` 序列化兼容旧数据）。建议先在独立分支做 spike，按上述子项拆提交；每项可单独回滚。
- 回滚：整批 revert + 回退镜像；**注意 Jackson 3/2 Redis 数据兼容**：若新旧序列化格式不兼容，需评估 Redis 数据清理/双读策略；Flyway 12 若已执行新迁移脚本，回退需 `flyway repair`/备份恢复方案（本批应避免新增迁移或先在隔离库验证）。

### 批 3：非阻塞清理（可并入 1b/2）

- POI 4.1.2 → 5.5.1（或 6.0.1）：消除 commons-compress 1.19/ xmlbeans 3.1.0 旧传递依赖；评估 Hutool `ExcelWriter` 兼容性；若只写不读且不兼容，可保留 4.1.2 并记录风险接受（CVE-2025-31672 仅读取触发）。
- jjwt 0.11.5 → 0.12.7 / 0.13.0：修复 CVE-2024-31033（≤0.12.5），API 迁移 + JWT 单测 `FileReceiptVerifierTest`/`TokenAuthenticationFilterTest`。
- Hutool 5.8.22 → 5.8.48；考虑从 `hutool-all` 收窄为 `hutool-core` + `hutool-poi`（项目仅用 `DateUtil`、`ExcelUtil`/`ExcelWriter`；减小体积与攻击面）。
- `spring-boot-devtools`：仅开发用且 `optional`；Boot repackage 默认排除。若不依赖热重启可删除；若保留，继续 `optional=true`，生产镜像不打包。
- `spring-boot-starter-actuator`：保留，但确认 `management.endpoints.web.exposure.include` 仅 health（或最小集合），并继续要求 `ROLE_super_admin`。
- 其他：Lombok 1.18.48、JaCoCo 0.8.16、ip2region 3.3.8；`jackson-databind`/`jackson-datatype-jsr310` 显式声明与 starter-json 重复但无害，可保留（便于锁定）。

## 5. 查询范围与未验证项

- 已查询 OSV 的 85 个坐标（升级前基线；批 1a 后按同一组 85 坐标复核，见 §2.4）：全部直接依赖 + 关键传递依赖（Tomcat、Spring Framework 各模块、Security、Spring Data、Netty、Logback、Jackson、MariaDB、MySQL、Flyway、MyBatis/Plus、jsqlparser、POI、commons-compress、xmlbeans、Hutool、jjwt、Lombok、JaCoCo、ip2region、HikariCP、Lettuce、Reactor、SnakeYAML、Log4j、json-smart、JUnit/Mockito 等）；基线原始结果在 `.work/dep-audit/osv-backend-all.json`。
- 未逐项查询的传递依赖/测试依赖（如 `jna`、caffeine、checker-qual、byte-buddy、xmlunit、hamcrest 等）未纳入 85 坐标口径的统计（当前依赖树共 141 个唯一坐标）；如需完整 SBOM 建议引入 CycloneDX/OWASP Dependency-Check。
- 未做漏洞 PoC/渗透验证；CVSS 数值未逐项换算；OSV 结果随公告更新会变化（基线记录时间 2026-12-23；批 1a 后复核时间 2026-12-24，同 85 坐标口径复算基线为 122 个唯一公告，与 §2 一致）。
- 升级前审计本机无 JDK、未跑 Maven 测试；批 1a 已由隔离环境 `clean verify`（189 tests，行覆盖 57.80%、指令覆盖 59.63%）与 CI run `51360796428`（head `c44a85d`，189 tests）验证；本次 2026-12-24 修订仅改文档与依赖树、未重跑完整测试，依赖树由容器 Maven 重跑（见 §4/§8）。未验证 Boot 3.5.16 / 4.2.1 的实际编译与测试通过性（需在实施批次验证）。
- `spring-boot-starter-web`、`starter-aop` 在 Boot 4.2 的兼容性依据为 4.2.1 BOM/POM 实测；未做实际编译验证。
- Boot 4.2 的 Jackson 3 与 `RedisConfig`/`GenericJackson2JsonRedisSerializer` 的实际兼容性、Flyway 12 与 MariaDB 11.4 迁移兼容性、Hutool+POI 5.x 兼容性均为**待验证**，不是已确认结论。
- `spring-security` CVE-2026-22732 在 6.2.8 的实际触发条件、`CVE-2026-22735` SSE 触发条件、`CVE-2026-22737/41844/41242` 等 Spring MVC 中低危公告在 6.1.15 下的可达性、Tomcat CVE-2026-24880 在反代链路下的可利用性均为**待验证**（批 1a 已升 Tomcat 10.1.63，OSV 0）。

## 6. 未用 / 重复依赖评估

| 依赖 | 结论 | 依据 |
|---|---|---|
| `com.mysql:mysql-connector-j:8.3.0` | **保留（兼容依赖）**；运行时未引用 | `AGENTS.md` §2 明确“保留 `mysql-connector-j` 兼容依赖”；`application.yml`/模板、测试、部署均用 `org.mariadb.jdbc.Driver`/`jdbc:mariadb`，无 `jdbc:mysql` 或 `com.mysql` 引用；OSV 0。从最小化角度是冗余，但按仓库约定不直接删除；如保留，Boot 4.2 将由 BOM 管理为 26.10.0，需回归（当前仅 MariaDB 验证） |
| `org.mybatis.spring.boot:mybatis-spring-boot-starter:3.0.3` | **建议评估移除/统一**（与 MyBatis-Plus 重复） | 项目使用 `BaseMapper`/`@TableName`（MP）与 `@Mapper`；`mybatis-plus-spring-boot-autoconfigure` 已注册 `AutoConfiguration.imports`（MybatisPlusAutoConfiguration），plain starter 也注册 MybatisAutoConfiguration，存在 `SqlSessionFactory` 自动配置顺序竞争；当前能跑属排序结果，不应依赖。`AGENTS.md` 仍将 MyBatis 3.0.3 列为栈组件，故先验证 MP autoconfig 生效（如临时移除后跑 `clean verify`）再统一到 `mybatis-plus-spring-boot3/4-starter` |
| `com.baomidou:mybatis-plus-boot-starter:3.5.5` | **替换 artifact** | 该 POM 以 Spring Boot 2.7.15/mybatis-spring 2.1.2 编译；Boot 3 应用应使用 `mybatis-plus-spring-boot3-starter`（Boot 4 用 `mybatis-plus-spring-boot4-starter`） |
| `spring-boot-devtools` | 可选删除/保留 optional | 仅开发热重启；生产 repackage 默认排除；`optional=true` |
| `spring-boot-starter-aop` | 保留（Boot 4 改 `starter-aspectj`） | `LogAspect` 使用 `@Aspect`/`@Around` |
| `org.lionsoul:ip2region` | 保留 | `IpLocationService` 使用 |
| `cn.hutool:hutool-all` | 保留或收窄 | 仅用 `DateUtil`、`ExcelUtil`/`ExcelWriter`；可改 `hutool-core`+`hutool-poi` |
| `spring-boot-starter-actuator` | 保留 | `/actuator/health` 受 `ROLE_super_admin` 保护；注意仅暴露必要端点 |
| `com.fasterxml.jackson.core:jackson-databind` / `jackson-datatype-jsr310` | 保留（重复但无害） | `starter-json` 已包含；显式声明便于版本审计；Boot 4 需按 Jackson 策略调整 |
| `flyway-core` + `flyway-mysql` | 保留 | B07；MariaDB 需要 `flyway-mysql`；Boot 4 改 `spring-boot-starter-flyway` |
| `spring-boot-starter-test` | 保留 | 现有测试使用；Boot 4 需确认测试 starter 拆包 |

## 7. 依赖机器人建议（Dependabot / Renovate）

- 当前仓库无 `.github/dependabot.yml`。建议 **Dependabot**（原生、配置简单），**仅创建可审查 PR，不自动合并**；`open-pull-requests-limit` 控制噪声；安全更新与版本更新分开。
- 示例（需由 Lead/配置任务落盘，本 PR 未改）：
  ```yaml
  version: 2
  updates:
    - package-ecosystem: "maven"
      directory: "/"
      schedule:
        interval: "weekly"
        day: "monday"
      open-pull-requests-limit: 5
      labels: ["dependencies", "backend"]
      groups:
        spring-patch:
          patterns:
            - "org.springframework.boot:*"
            - "org.springframework:*"
            - "org.springframework.security:*"
          update-types: ["minor", "patch"]
        test-libs:
          patterns:
            - "org.junit*:*"
            - "org.mockito*:*"
            - "org.assertj*:*"
          update-types: ["minor", "patch"]
      ignore:
        - dependency-name: "org.springframework.boot:spring-boot-starter-parent"
          update-types: ["version-update:semver-major"]
        - dependency-name: "io.jsonwebtoken:*"
          update-types: ["version-update:semver-major"]
  ```
- 约束：major（Boot 4、jjwt 0.12+、POI 5+、MyBatis-Plus 3.5.19 等）不进自动组，由人工按本报告批次处理；Dependabot 不得开启 auto-merge；每个 PR 必须附 `clean verify` 结果与回归说明。
- Renovate 备选：`automerge: false`、`rangeStrategy: "bump"`、`prConcurrentLimit: 5`、按 `packageRules` 分组、major 单独配置；同样不作自动合并。

## 8. 复现命令

```bash
# 依赖树（按当前 pom；容器 + 隔离配置；写入本目录）
# 2026-12-24 修订时在修复 worktree 执行：
REPO_DIR=/root/gameeval-sys/.work/fix/backend-b05 \
  /root/gameeval-sys/.work/run-be-tests.sh dependency:tree \
  -DoutputFile=/app/docs/dependencies/dependency-tree.txt

# OSV 单条查询（示例；当前 Tomcat 10.1.63 应返回 {}；基线 10.1.20 可复现 §2 命中）
curl -sS -X POST https://api.osv.dev/v1/query \
  -H 'Content-Type: application/json' \
  -d '{"package":{"name":"org.apache.tomcat.embed:tomcat-embed-core","ecosystem":"Maven"},"version":"10.1.63"}'

# OSV 批量查询（复现 §2.4：对同一 85 坐标的当前解析版本查询；端点 /v1/querybatch，Body 为 {"queries":[...]})

# 生命周期（示例）
curl -sS https://endoflife.date/api/spring-boot.json

# 升级批次验证（CI 等价；本机无 JDK，使用容器/仓库脚本）
./scripts/run-backend-tests.sh clean verify
```
