# GameEvalSys 集成测试方案

## 1. 概述

本文档描述 GameEvalSys 后端项目的集成测试方案。集成测试的目标是验证各模块之间的交互是否正常，包括数据访问层（MyBatis Mapper）、Service 层、Controller 层以及外部组件（MySQL/MariaDB、Redis）的协同工作。

## 2. 测试策略

### 2.1 测试金字塔

```
        ╱╲
       ╱  ╲
      ╱ E2E╲          ← 少量端到端测试
     ╱──────╲
    ╱ 集成   ╲        ← 中等数量集成测试
   ╱──────────╲
  ╱  单元测试   ╲     ← 大量单元测试
 ╱──────────────╲
```

- **单元测试**: 使用 Mockito 隔离依赖，测试单一 Service 方法
- **集成测试**: 使用 Spring Boot Test + Testcontainers（或嵌入式数据库）测试 Service + Mapper 的完整链路
- **端到端测试**: 验证完整 API 请求响应流程（Controller → Service → Mapper → DB）

### 2.2 测试范围

| 层级 | 范围 | 工具 |
|------|------|------|
| L1 - Repository | Mapper SQL 正确性 | MyBatis-Spring-Boot-Starter-Test + H2/Testcontainers |
| L2 - Service | Service + Mapper 集成 | @SpringBootTest + MockBean |
| L3 - Controller | 完整 HTTP 请求-响应 | @WebMvcTest + MockMvc |
| L4 - 全链路 | 真实 DB + Redis 环境 | @SpringBootTest + Testcontainers |

## 3. 测试环境

### 3.1 环境配置

在 `src/test/resources/application-test.yml` 中配置测试环境：

> 以下为本地隔离测试环境示例（`deploy/test` 默认端口 13306/16380，实际以环境变量覆盖）；口令为占位符，**禁止提交真实凭据**。

```yaml
spring:
  datasource:
    driver-class-name: org.mariadb.jdbc.Driver
    url: jdbc:mariadb://127.0.0.1:13306/gameeval_test?useUnicode=true&characterEncoding=utf8&allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Shanghai
    username: root
    password: <test-db-password>
    hikari:
      minimum-idle: 2
      maximum-pool-size: 5

  data:
    redis:
      host: 127.0.0.1
      port: 16380
      password: <test-redis-password>
      database: 1
      timeout: 3000ms
      lettuce:
        pool:
          max-active: 4
          max-idle: 4
          min-idle: 0
          max-wait: 3000ms
```

### 3.2 前置条件

- MariaDB 实例运行中，数据库 gameeval_test 已创建并导入测试数据
- Redis 实例运行中

## 4. 集成测试用例

### 4.1 Service + Mapper 集成测试

#### 4.1.1 打分标准集成测试

| 用例编号 | 测试场景 | 验证点 |
|---------|---------|--------|
| IT-SS-01 | 创建打分标准完整流程 | Service → Mapper(insert) → 验证数据库写入 |
| IT-SS-02 | 查询打分标准列表 | 从数据库读取并正确分页 |
| IT-SS-03 | 编辑打分标准（更新名称和分类） | 事务正确性，数据一致性 |
| IT-SS-04 | 删除分类和指标级联 | 事务回滚验证 |

#### 4.1.2 项目集成测试

| 用例编号 | 测试场景 | 验证点 |
|---------|---------|--------|
| IT-PJ-01 | 创建项目完整流程 | Service → Mapper(insert) → DB 数据验证 |
| IT-PJ-02 | 项目分页查询 | 多条件过滤 + 分页正确性 |
| IT-PJ-03 | 项目状态流转 | 状态字段更新一致性 |

#### 4.1.3 系统监控集成测试

| 用例编号 | 测试场景 | 验证点 |
|---------|---------|--------|
| IT-MON-01 | 获取系统监控仪表盘 | 数据库连接状态、Redis 连接状态 |
| IT-MON-02 | 数据源健康检查 | 真实连接池状态 |

### 4.2 Controller 集成测试

#### 4.2.1 REST API 测试

| 用例编号 | 测试场景 | 验证点 |
|---------|---------|--------|
| IT-CTRL-01 | GET /admin/monitor/health | HTTP 200 + 正确响应体 |
| IT-CTRL-02 | GET /admin/monitor/datasource | 返回数据源连接池信息 |
| IT-CTRL-03 | GET /admin/monitor/jvm | 返回 JVM 内存指标 |
| IT-CTRL-04 | GET /admin/monitor/stream | SSE 流正常建立 |

### 4.3 缓存 + 数据库一致性测试

| 用例编号 | 测试场景 | 验证点 |
|---------|---------|--------|
| IT-CACHE-01 | Redis 缓存穿透防护 | 空值缓存写入和命中 |
| IT-CACHE-02 | 缓存更新一致性 | 数据更新后缓存失效 |

## 5. 测试数据管理

### 5.1 测试数据初始化

- 使用 `data.sql` / `schema.sql` 初始化测试数据
- 每个测试类使用 `@Sql` 注解加载特定测试数据
- 测试完成后使用事务回滚清理数据

### 5.2 测试数据隔离

```java
@SpringBootTest
@Transactional  // 自动回滚
@ActiveProfiles("test")
class ScoringStandardIntegrationTest {
    // 每个测试方法独立事务，测试结束自动回滚
}
```

## 6. 测试覆盖要求

### 6.1 覆盖率目标

- **行覆盖率**: ≥ 80%
- **分支覆盖率**: ≥ 70%
- **方法覆盖率**: ≥ 85%

### 6.2 需覆盖的关键路径

1. ✅ 正常业务路径（CRUD 成功）
2. ✅ 权限校验路径（admin/non-admin）
3. ✅ 数据校验路径（参数异常）
4. ✅ 缓存路径（命中/未命中/穿透）
5. ✅ 异常路径（DB异常、连接超时）
6. ✅ 边界条件（空列表、分页边界）

## 7. 执行方式

### 7.1 Maven 命令

```bash
# 执行所有单元测试（跳过集成测试）
mvn test -Dspring.profiles.active=test

# 执行所有测试（含集成测试）
mvn verify

# 执行特定测试类
mvn test -Dtest=ScoringStandardServiceImplTest

# 生成覆盖率报告
mvn jacoco:report
```

### 7.2 IDE 执行

在 IntelliJ IDEA 或 VS Code 中：
1. 右键测试类 → Run as JUnit Test
2. 设置 Active Profile 为 `test`

## 8. 测试报告

测试执行后生成的报告：

| 报告类型 | 路径 | 说明 |
|---------|------|------|
| Surefire 报告 | `target/surefire-reports/` | 测试执行结果 XML |
| JaCoCo 报告 | `target/site/jacoco/index.html` | 代码覆盖率报告（需配置 JaCoCo 插件） |
| 日志输出 | `target/test-output/` | 测试日志 |

## 9. JaCoCo 配置（pom.xml 新增）

```xml
<plugin>
    <groupId>org.jacoco</groupId>
    <artifactId>jacoco-maven-plugin</artifactId>
    <version>0.8.11</version>
    <executions>
        <execution>
            <id>prepare-agent</id>
            <goals><goal>prepare-agent</goal></goals>
        </execution>
        <execution>
            <id>report</id>
            <phase>verify</phase>
            <goals><goal>report</goal></goals>
        </execution>
        <execution>
            <id>check</id>
            <goals><goal>check</goal></goals>
            <configuration>
                <rules>
                    <rule>
                        <element>BUNDLE</element>
                        <limits>
                            <limit>
                                <counter>LINE</counter>
                                <value>COVEREDRATIO</value>
                                <minimum>0.50</minimum>
                            </limit>
                        </limits>
                    </rule>
                </rules>
            </configuration>
        </execution>
    </executions>
</plugin>
```
