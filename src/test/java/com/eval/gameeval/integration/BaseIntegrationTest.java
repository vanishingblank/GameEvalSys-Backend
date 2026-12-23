package com.eval.gameeval.integration;

import org.junit.jupiter.api.BeforeAll;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

/**
 * 集成测试基类
 * <p>
 * 所有集成测试继承此类，统一配置测试环境和事务管理。
 * 使用 @Transactional 确保每个测试方法的事务自动回滚，不污染数据库。
 * 每个测试方法前通过 classpath:db/test-fixtures.sql 注入确定性基础数据
 *（测试用户 ID 1~4），这些插入位于测试事务内，会随事务一起回滚。
 * 测试库与 Redis 连接由 application-test.yml 提供，可用 SPRING_DATASOURCE_* /
 * SPRING_DATA_REDIS_* 环境变量覆盖（见 deploy/test 与 scripts/run-backend-tests.sh）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Transactional
@Sql(scripts = "classpath:db/test-fixtures.sql", executionPhase = Sql.ExecutionPhase.BEFORE_TEST_METHOD)
public abstract class BaseIntegrationTest {

    /**
     * 测试前检查环境是否可用
     */
    @BeforeAll
    static void beforeAll() {
        // 可在此处添加环境预检查逻辑
        System.setProperty("APP_CACHE_SCHEDULER_ENABLED", "false");
        System.out.println("============================================");
        System.out.println("  GameEvalSys 集成测试环境初始化");
        System.out.println("  Profile: test");
        System.out.println("============================================");
    }

    /**
     * 可选的动态属性覆盖
     * 子类可以重写此方法来覆盖特定的配置属性
     */
    @DynamicPropertySource
    static void dynamicProperties(DynamicPropertyRegistry registry) {
        // 留空，子类可按需覆盖
    }
}
