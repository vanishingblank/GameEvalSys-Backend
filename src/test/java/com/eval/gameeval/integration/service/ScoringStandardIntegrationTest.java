package com.eval.gameeval.integration.service;

import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.integration.BaseIntegrationTest;
import com.eval.gameeval.mapper.ScoringIndicatorCategoryMapper;
import com.eval.gameeval.mapper.ScoringIndicatorMapper;
import com.eval.gameeval.mapper.ScoringStandardMapper;
import com.eval.gameeval.models.DTO.Scoring.RubricLevel;
import com.eval.gameeval.models.DTO.Scoring.ScoringStandardCreateDTO;
import com.eval.gameeval.models.DTO.Scoring.ScoringStandardQueryDTO;
import com.eval.gameeval.models.DTO.Scoring.ScoringStandardUpdateDTO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.ScoringStandardPageVO;
import com.eval.gameeval.models.VO.ScoringStandardVO;
import com.eval.gameeval.models.entity.ScoringStandard;
import com.eval.gameeval.service.IScoringStandardService;
import com.eval.gameeval.util.OverviewCacheUtil;
import com.eval.gameeval.util.StandardCacheUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.SoftAssertions.assertSoftly;

/**
 * 打分标准集成测试
 * <p>
 * 验证 ScoringStandardService + Mapper + Database 的完整链路。
 * 测试级别：L2 - Service + 真实数据库
 */
@DisplayName("打分标准集成测试")
class ScoringStandardIntegrationTest extends BaseIntegrationTest {

    @Resource
    private IScoringStandardService scoringStandardService;

    @Resource
    private ScoringStandardMapper standardMapper;

    @Resource
    private ScoringIndicatorCategoryMapper categoryMapper;

    @Resource
    private ScoringIndicatorMapper indicatorMapper;

    @Resource
    private ObjectMapper objectMapper;

    @Resource
    private StandardCacheUtil standardCacheUtil;

    @Resource
    private OverviewCacheUtil overviewCacheUtil;

    @Resource
    private JdbcTemplate jdbcTemplate;

    @Resource
    private PlatformTransactionManager transactionManager;

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("创建第二项命中数据库长度约束后，主表、分类和首项回滚，缓存保留")
    void createStandardRollsBackWhenSecondIndicatorViolatesDatabaseConstraint() {
        String standardName = shortTestName("创建回滚");
        String categoryName = shortTestName("分类");
        String firstName = shortTestName("首项");
        String secondName = shortTestName("第二项");
        var request = new ScoringStandardCreateDTO().setName(standardName).setCategories(List.of(
                new ScoringStandardCreateDTO.CategoryDTO().setName(categoryName).setIndicators(List.of(
                        new ScoringStandardCreateDTO.IndicatorDTO().setName(firstName)
                                .setMinScore(0).setMaxScore(1),
                        new ScoringStandardCreateDTO.IndicatorDTO().setName(secondName)
                                .setMinScore(0).setMaxScore(1).setDescription("字".repeat(501))))));

        try {
            scoringStandardService.getStandardList(1L, new ScoringStandardQueryDTO());
            scoringStandardService.getStandardOverview(1L);
            var listBefore = standardCacheUtil.getStandardListCache();
            var overviewBefore = overviewCacheUtil.getStandardOverviewCache();
            assertThat(listBefore).isNotNull();
            assertThat(overviewBefore).isNotNull();

            assertSoftly(softly -> {
                softly.assertThatThrownBy(() -> scoringStandardService.createStandard(1L, request))
                        .isInstanceOf(DataAccessException.class)
                        .rootCause().isInstanceOfSatisfying(SQLException.class, exception -> {
                            assertThat(exception.getErrorCode()).isEqualTo(1406);
                            assertThat(exception.getMessage()).contains("Data too long for column 'description'");
                        });
                softly.assertThat(standardMapper.selectByName(standardName)).isNull();
                softly.assertThat(jdbcTemplate.queryForList(
                        "SELECT id FROM scoring_indicator_category WHERE name = ?", Long.class, categoryName))
                        .isEmpty();
                softly.assertThat(jdbcTemplate.queryForList(
                        "SELECT id FROM scoring_indicator WHERE name IN (?, ?)", Long.class, firstName, secondName))
                        .isEmpty();
                softly.assertThat(standardCacheUtil.getStandardListCache()).isEqualTo(listBefore);
                softly.assertThat(overviewCacheUtil.getStandardOverviewCache()).isEqualTo(overviewBefore);
            });
        } finally {
            jdbcTemplate.update("DELETE FROM scoring_standard WHERE name = ?", standardName);
            standardCacheUtil.clearStandardCache();
            overviewCacheUtil.clearStandardOverviewCache();
        }
    }

    @Test
    @DisplayName("第二项分档重叠或缺档时拒绝创建，数据库与缓存不发生变化")
    void invalidSecondRubricLeavesDatabaseAndCachesIntact() throws Exception {
        String name = shortTestName("分档");
        ScoringStandardCreateDTO request = objectMapper.readValue("""
                {"name":"%s","categories":[{"name":"分类","indicators":[
                  {"name":"首项","minScore":0,"maxScore":1,"rubricLevels":[
                    {"label":"起步","minScore":0,"maxScore":0,"description":"尚未达到要求"},
                    {"label":"完成","minScore":1,"maxScore":1,"description":"已达到要求"}]},
                  {"name":"第二项","minScore":0,"maxScore":15,"rubricLevels":[
                    {"label":"起步","minScore":0,"maxScore":12,"description":"尚未达到要求"},
                    {"label":"完成","minScore":12,"maxScore":15,"description":"已达到要求"}]}
                ]}]}
                """.formatted(name), ScoringStandardCreateDTO.class);
        scoringStandardService.getStandardList(1L, new ScoringStandardQueryDTO());
        scoringStandardService.getStandardOverview(1L);
        Object listBefore = standardCacheUtil.getStandardListCache();
        Object overviewBefore = overviewCacheUtil.getStandardOverviewCache();
        assertThat(listBefore).isNotNull();
        assertThat(overviewBefore).isNotNull();

        int overlapCode = businessCode(() -> scoringStandardService.createStandard(1L, request));
        request.getCategories().get(0).getIndicators().get(1).getRubricLevels().get(1).setMinScore(14);
        int gapCode = businessCode(() -> scoringStandardService.createStandard(1L, request));

        assertSoftly(softly -> {
            softly.assertThat(overlapCode).as("分档重叠").isEqualTo(400);
            softly.assertThat(gapCode).as("整数 13 未被覆盖").isEqualTo(400);
            softly.assertThat(standardMapper.selectByName(name)).isNull();
            softly.assertThat(standardCacheUtil.getStandardListCache()).isEqualTo(listBefore);
            softly.assertThat(overviewCacheUtil.getStandardOverviewCache()).isEqualTo(overviewBefore);
        });
    }

    @Test
    @DisplayName("编辑的第二项名称非法时不修改主表或首项")
    void invalidSecondLegacyIndicatorLeavesExistingRowsIntact() {
        String originalName = shortTestName("旧标准");
        String editedName = shortTestName("新标准");
        var createRequest = new ScoringStandardCreateDTO().setName(originalName).setCategories(List.of(
                new ScoringStandardCreateDTO.CategoryDTO().setName("旧分类").setIndicators(List.of(
                        new ScoringStandardCreateDTO.IndicatorDTO().setName("旧指标").setMinScore(0).setMaxScore(15)))));
        var original = scoringStandardService.createStandard(1L, createRequest).getData();
        Long standardId = original.getId();
        Long categoryId = original.getCategories().get(0).getId();
        Long indicatorId = original.getIndicators().get(0).getId();
        var updateRequest = new ScoringStandardUpdateDTO().setName(editedName).setCategories(List.of(
                new ScoringStandardUpdateDTO.CategoryDTO().setId(categoryId).setName("新分类").setIndicators(List.of(
                        new ScoringStandardUpdateDTO.IndicatorDTO().setId(indicatorId).setName("新指标")
                                .setMinScore(0).setMaxScore(10),
                        new ScoringStandardUpdateDTO.IndicatorDTO().setName(" ").setMinScore(0).setMaxScore(1)))));

        int code = businessCode(() -> scoringStandardService.updateStandard(1L, standardId, updateRequest));

        assertSoftly(softly -> {
            softly.assertThat(code).isEqualTo(400);
            softly.assertThat(standardMapper.selectById(standardId).getName()).isEqualTo(originalName);
            softly.assertThat(categoryMapper.selectById(categoryId).getName()).isEqualTo("旧分类");
            softly.assertThat(indicatorMapper.selectById(indicatorId).getName()).isEqualTo("旧指标");
        });
    }

    @Test
    @DisplayName("非百分制标准分档往返，旧编辑保留分档，可替换或清空")
    void rubricRoundTripsAndExplicitEditsControlReplacement() throws Exception {
        List<RubricLevel> originalLevels = List.of(
                new RubricLevel("合格", 9, 12, "达到基本要求"),
                new RubricLevel("优秀", 13, 15, "超过基本要求"));
        List<RubricLevel> binaryLevels = List.of(
                new RubricLevel("起步", 0, 0, "尚未完成"),
                new RubricLevel("完成", 1, 1, "已完成"));
        var request = new ScoringStandardCreateDTO().setName(shortTestName("分档往返")).setIndicators(List.of(
                new ScoringStandardCreateDTO.IndicatorDTO().setName("表现")
                        .setMinScore(9).setMaxScore(15).setRubricLevels(originalLevels),
                new ScoringStandardCreateDTO.IndicatorDTO().setName("完成")
                        .setMinScore(0).setMaxScore(1).setRubricLevels(binaryLevels)));
        var createResponse = scoringStandardService.createStandard(1L, request);
        assertThat(createResponse.getCode()).isEqualTo(200);
        var created = createResponse.getData();
        Long standardId = created.getId();
        Long categoryId = created.getCategories().get(0).getId();
        Long indicatorId = created.getIndicators().get(0).getId();
        Long binaryId = created.getIndicators().get(1).getId();
        assertThat(created.getIndicators().get(0).getRubricLevels()).isEqualTo(originalLevels);
        assertThat(created.getCategories().get(0).getIndicators().get(0).getRubricLevels()).isEqualTo(originalLevels);
        assertThat(indicatorMapper.selectById(binaryId).getRubricLevels()).isEqualTo(binaryLevels);
        assertThat(created.getIndicators()).extracting(ScoringStandardVO.IndicatorVO::getMaxScore)
                .containsExactly(15, 1);

        var json = objectMapper.valueToTree(created);
        assertThat(json.path("id").textValue()).isEqualTo(Long.toString(standardId));
        assertThat(json.path("categories").path(0).path("id").textValue()).isEqualTo(Long.toString(categoryId));
        assertThat(json.path("indicators").path(0).path("id").textValue()).isEqualTo(Long.toString(indicatorId));
        assertThat(json.path("indicators").path(0).path("categoryId").textValue()).isEqualTo(Long.toString(categoryId));
        var legacyUpdate = objectMapper.readValue("""
                {"categories":[{"id":"%s","name":"默认分类","indicators":[
                  {"id":"%s","name":"表现","minScore":9,"maxScore":15},
                  {"id":%d,"name":"完成","minScore":0,"maxScore":1,"rubricLevels":null}]}]}
                """.formatted(categoryId, indicatorId, binaryId), ScoringStandardUpdateDTO.class);
        assertThat(scoringStandardService.updateStandard(1L, standardId, legacyUpdate).getCode()).isEqualTo(200);
        assertThat(indicatorMapper.selectById(indicatorId).getRubricLevels()).isEqualTo(originalLevels);
        assertThat(indicatorMapper.selectById(binaryId).getRubricLevels()).isEqualTo(binaryLevels);

        var first = legacyUpdate.getCategories().get(0).getIndicators().get(0);
        first.setMaxScore(10);
        assertThatExceptionOfType(BusinessException.class)
                .isThrownBy(() -> scoringStandardService.updateStandard(1L, standardId, legacyUpdate))
                .withMessageContaining("替换或清空");
        assertThat(indicatorMapper.selectById(indicatorId).getMaxScore()).isEqualTo(15);
        assertThat(indicatorMapper.selectById(indicatorId).getRubricLevels()).isEqualTo(originalLevels);

        List<RubricLevel> changedLevels = List.of(
                new RubricLevel("合格", 9, 9, "达到基本要求"),
                new RubricLevel("优秀", 10, 10, "超过基本要求"));
        first.setRubricLevels(changedLevels);
        assertThat(scoringStandardService.updateStandard(1L, standardId, legacyUpdate).getCode()).isEqualTo(200);
        assertThat(indicatorMapper.selectById(indicatorId).getRubricLevels()).isEqualTo(changedLevels);

        first.setRubricLevels(List.of());
        assertThat(scoringStandardService.updateStandard(1L, standardId, legacyUpdate).getCode()).isEqualTo(200);
        assertThat(indicatorMapper.selectById(indicatorId).getRubricLevels()).isNull();
        assertThat(indicatorMapper.selectById(indicatorId).getMaxScore()).isEqualTo(10);
    }

    @Test
    @DisplayName("跨标准或重复的编辑指标整单拒绝")
    void foreignAndDuplicateIndicatorsRejectTheEntireUpdate() {
        var original = createStandardWithOneIndicator("原标准");
        var other = createStandardWithOneIndicator("另一标准");
        Long otherIndicatorId = other.getIndicators().get(0).getId();
        var validIndicator = new ScoringStandardUpdateDTO.IndicatorDTO().setId(original.getIndicators().get(0).getId())
                .setName("不应写入的指标").setMinScore(0).setMaxScore(10);
        var invalidIndicator = new ScoringStandardUpdateDTO.IndicatorDTO().setId(otherIndicatorId)
                .setName("外部指标").setMinScore(0).setMaxScore(15);
        var category = new ScoringStandardUpdateDTO.CategoryDTO().setId(original.getCategories().get(0).getId())
                .setName("不应写入的分类").setIndicators(List.of(validIndicator, invalidIndicator));
        var update = new ScoringStandardUpdateDTO().setName(shortTestName("不应写入")).setCategories(List.of(category));

        assertThatExceptionOfType(BusinessException.class)
                .isThrownBy(() -> scoringStandardService.updateStandard(1L, original.getId(), update))
                .withMessageContaining("不属于当前打分标准");
        invalidIndicator.setId(validIndicator.getId());
        assertThatExceptionOfType(BusinessException.class)
                .isThrownBy(() -> scoringStandardService.updateStandard(1L, original.getId(), update))
                .withMessageContaining("重复");
        assertThat(standardMapper.selectById(original.getId()).getName()).isEqualTo(original.getName());
        assertThat(categoryMapper.selectById(category.getId()).getName()).isEqualTo("默认分类");
        assertThat(indicatorMapper.selectById(validIndicator.getId()).getName()).isEqualTo("指标");
        assertThat(indicatorMapper.selectById(validIndicator.getId()).getMaxScore()).isEqualTo(15);
        assertThat(indicatorMapper.selectById(otherIndicatorId).getName()).isEqualTo("指标");
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("持锁替换分档提交后，并发的旧客户端编辑保留最新分档")
    void legacyConcurrentEditPreservesRubricCommittedByLockOwner() throws Exception {
        List<RubricLevel> originalLevels = List.of(
                new RubricLevel("原低档", 0, 12, "原要求"),
                new RubricLevel("原高档", 13, 15, "原优秀"));
        List<RubricLevel> replacement = List.of(
                new RubricLevel("新低档", 0, 10, "新要求"),
                new RubricLevel("新高档", 11, 15, "新优秀"));
        var create = new ScoringStandardCreateDTO().setName(shortTestName("并发编辑")).setIndicators(List.of(
                new ScoringStandardCreateDTO.IndicatorDTO().setName("原指标")
                        .setMinScore(0).setMaxScore(15).setRubricLevels(originalLevels)));
        var created = scoringStandardService.createStandard(1L, create);
        assertThat(created.getCode()).isEqualTo(200);
        long standardId = created.getData().getId();
        long categoryId = created.getData().getCategories().get(0).getId();
        long indicatorId = created.getData().getIndicators().get(0).getId();

        var executor = Executors.newSingleThreadExecutor();
        try {
            var replaceRubric = new ScoringStandardUpdateDTO().setCategories(List.of(
                    new ScoringStandardUpdateDTO.CategoryDTO().setId(categoryId).setName("默认分类")
                            .setIndicators(List.of(new ScoringStandardUpdateDTO.IndicatorDTO()
                                    .setId(indicatorId).setName("原指标").setMinScore(0).setMaxScore(15)
                                    .setRubricLevels(replacement)))));
            var legacyEdit = objectMapper.readValue("""
                    {"categories":[{"id":"%d","name":"默认分类","indicators":[
                      {"id":"%d","name":"旧客户端编辑","minScore":0,"maxScore":15}]}]}
                    """.formatted(categoryId, indicatorId), ScoringStandardUpdateDTO.class);
            var legacyConnection = new CompletableFuture<Long>();
            var repeatableRead = new TransactionTemplate(transactionManager);
            repeatableRead.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
            var update = new TransactionTemplate(transactionManager).execute(status -> {
                assertThat(scoringStandardService.updateStandard(1L, standardId, replaceRubric).getCode())
                        .isEqualTo(200);
                var pendingEdit = executor.submit(() -> repeatableRead.execute(legacyStatus -> {
                    // Establish B's snapshot before A commits so a nonlocking indicator read sees the old rubric.
                    var snapshot = indicatorMapper.selectById(indicatorId).getRubricLevels();
                    legacyConnection.complete(jdbcTemplate.queryForObject("SELECT CONNECTION_ID()", Long.class));
                    assertThat(snapshot).isEqualTo(originalLevels);
                    return scoringStandardService.updateStandard(1L, standardId, legacyEdit);
                }));
                awaitStandardLockRead(legacyConnection.orTimeout(5, TimeUnit.SECONDS).join());
                return pendingEdit;
            });

            assertThat(update.get(10, TimeUnit.SECONDS).getCode()).isEqualTo(200);
            var persisted = indicatorMapper.selectById(indicatorId);
            assertThat(persisted.getName()).isEqualTo("旧客户端编辑");
            assertThat(persisted.getRubricLevels()).isEqualTo(replacement);
            var detail = scoringStandardService.getStandardDetail(1L, standardId).getData();
            assertThat(detail.getIndicators().get(0).getRubricLevels()).isEqualTo(replacement);
        } finally {
            executor.shutdownNow();
            try {
                assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
            } finally {
                jdbcTemplate.update("DELETE FROM scoring_indicator WHERE standard_id = ?", standardId);
                jdbcTemplate.update("DELETE FROM scoring_indicator_category WHERE standard_id = ?", standardId);
                jdbcTemplate.update("DELETE FROM scoring_standard WHERE id = ?", standardId);
                clearTestStandardCaches(standardId);
            }
        }
    }

    private void awaitStandardLockRead(long connectionId) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            Integer runningLockRead = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM information_schema.PROCESSLIST
                    WHERE ID = ?
                      AND LOWER(INFO) LIKE 'select%from scoring_standard where%for update%'
                    """, Integer.class, connectionId);
            if (Integer.valueOf(1).equals(runningLockRead)) {
                return;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(20));
        } while (System.nanoTime() < deadline);
        throw new AssertionError("旧客户端事务未到达标准行的锁定读");
    }

    @Test
    @DisplayName("编辑不存在的标准返回 404")
    void nonExistentStandardShouldReturn404() {
        assertThat(scoringStandardService.updateStandard(1L, Long.MAX_VALUE, new ScoringStandardUpdateDTO())
                .getCode()).isEqualTo(404);
    }

    @Test
    @DisplayName("仅编辑名称时保存新名称，拒绝使用其他标准的名称")
    void updateNameChecksForConflicts() {
        var standard = createStandardWithOneIndicator("原名称");
        var other = createStandardWithOneIndicator("已有名称");
        var request = new ScoringStandardUpdateDTO().setName(other.getName());

        var rejected = scoringStandardService.updateStandard(1L, standard.getId(), request);
        assertThat(rejected.getCode()).isEqualTo(400);
        assertThat(rejected.getMessage()).contains("已存在");
        assertThat(standardMapper.selectById(standard.getId()).getName()).isEqualTo(standard.getName());

        String renamed = shortTestName("新名称");
        assertThat(scoringStandardService.updateStandard(1L, standard.getId(), request.setName(renamed))
                .getCode()).isEqualTo(200);
        assertThat(standardMapper.selectById(standard.getId()).getName()).isEqualTo(renamed);
    }

    @Test
    @DisplayName("拒绝空分类名称且标准行内容保持完整")
    void emptyCategoryNameShouldReturn400() {
        var standard = createStandardWithOneIndicator("原标准");
        var persisted = standardMapper.selectById(standard.getId());
        var request = new ScoringStandardUpdateDTO().setName(shortTestName("不应写入")).setCategories(List.of(
                new ScoringStandardUpdateDTO.CategoryDTO().setName("")));
        assertThatExceptionOfType(BusinessException.class)
                .isThrownBy(() -> scoringStandardService.updateStandard(1L, standard.getId(), request))
                .withMessageContaining("分类名称不能为空")
                .satisfies(exception -> assertThat(exception.getCode()).isEqualTo(400));
        assertThat(standardMapper.selectById(standard.getId())).usingRecursiveComparison().isEqualTo(persisted);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @Sql(scripts = {"classpath:db/test-fixtures.sql", "classpath:db/scoring-fixtures.sql"})
    @Sql(scripts = "classpath:db/scoring-fixtures-cleanup.sql", executionPhase = Sql.ExecutionPhase.AFTER_TEST_METHOD)
    @DisplayName("缓存只在提交后失效，已引用指标的删除失败时整个编辑回滚")
    void cacheInvalidationWaitsForRealCommitAndSkipsDatabaseRollback() {
        long standardId = 9001L;
        String updatedName = shortTestName("已提交");
        List<RubricLevel> levels = List.of(
                new RubricLevel("合格", 0, 6, "达到基本要求"),
                new RubricLevel("优秀", 7, 10, "超过基本要求"));
        var kept = new ScoringStandardUpdateDTO.IndicatorDTO().setId(9001L).setName("功能完整性")
                .setMinScore(0).setMaxScore(10).setRubricLevels(levels);
        var referenced = new ScoringStandardUpdateDTO.IndicatorDTO().setId(9002L).setName("性能表现")
                .setMinScore(0).setMaxScore(20);
        var third = new ScoringStandardUpdateDTO.IndicatorDTO().setId(9003L).setName("创新程度")
                .setMinScore(1).setMaxScore(5);
        var category = new ScoringStandardUpdateDTO.CategoryDTO().setId(9001L).setName("综合")
                .setIndicators(List.of(kept, referenced, third));
        var update = new ScoringStandardUpdateDTO().setName(updatedName).setCategories(List.of(category));

        clearTestStandardCaches(standardId);
        try {
            var original = scoringStandardService.getStandardDetail(1L, standardId).getData();
            assertThat(original.getIndicators().get(0).getRubricLevels()).isNull();
            scoringStandardService.getStandardList(1L, new ScoringStandardQueryDTO());
            scoringStandardService.getStandardOverview(1L);
            Object listBefore = standardCacheUtil.getStandardListCache();
            Object overviewBefore = overviewCacheUtil.getStandardOverviewCache();
            assertThat(listBefore).isNotNull();
            assertThat(overviewBefore).isNotNull();

            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                assertThat(scoringStandardService.updateStandard(1L, standardId, update).getCode()).isEqualTo(200);
                assertThat(standardCacheUtil.getStandardDetailCache(standardId)).isEqualTo(original);
                assertThat(standardCacheUtil.getStandardListCache()).isEqualTo(listBefore);
                assertThat(overviewCacheUtil.getStandardOverviewCache()).isEqualTo(overviewBefore);
            });
            assertThat(standardCacheUtil.getStandardDetailCache(standardId)).isNull();
            assertThat(standardCacheUtil.getStandardListCache()).isNull();
            assertThat(overviewCacheUtil.getStandardOverviewCache()).isNull();

            var committed = scoringStandardService.getStandardDetail(1L, standardId).getData();
            assertThat(committed.getName()).isEqualTo(updatedName);
            assertThat(committed.getCategories().get(0).getIndicators().get(0).getRubricLevels()).isEqualTo(levels);
            assertThat(standardCacheUtil.getStandardDetailCache(standardId)).isEqualTo(committed);
            var query = new ScoringStandardQueryDTO().setKeyWords(updatedName);
            var listed = scoringStandardService.getStandardList(1L, query).getData().getList();
            assertThat(listed).containsExactly(committed);
            scoringStandardService.getStandardOverview(1L);
            Object committedListCache = standardCacheUtil.getStandardListCache();
            Object committedOverviewCache = overviewCacheUtil.getStandardOverviewCache();
            assertThat(committedListCache).isNotNull();
            assertThat(committedOverviewCache).isNotNull();

            jdbcTemplate.update("""
                    INSERT INTO scoring_record (project_id, group_info_id, user_id, total_score)
                    VALUES (9001, 9001, 3, 5.50)
                    """);
            jdbcTemplate.update("""
                    INSERT INTO scoring_record_detail (record_id, indicator_id, score)
                    SELECT id, 9002, 5.50 FROM scoring_record WHERE project_id = 9001 AND user_id = 3
                    """);
            update.setName(shortTestName("回滚"));
            kept.setName("不应保留的内容").setRubricLevels(List.of());
            category.setIndicators(List.of(kept, third));

            assertThatExceptionOfType(DataIntegrityViolationException.class)
                    .isThrownBy(() -> scoringStandardService.updateStandard(1L, standardId, update))
                    .withMessageContaining("fk_detail_indicator");
            assertThat(standardMapper.selectById(standardId).getName()).isEqualTo(updatedName);
            assertThat(indicatorMapper.selectById(9001L).getName()).isEqualTo("功能完整性");
            assertThat(indicatorMapper.selectById(9001L).getRubricLevels()).isEqualTo(levels);
            assertThat(indicatorMapper.selectById(9002L)).isNotNull();
            assertThat(standardCacheUtil.getStandardDetailCache(standardId)).isEqualTo(committed);
            assertThat(standardCacheUtil.getStandardListCache()).isEqualTo(committedListCache);
            assertThat(overviewCacheUtil.getStandardOverviewCache()).isEqualTo(committedOverviewCache);
        } finally {
            clearTestStandardCaches(standardId);
        }
    }

    private void clearTestStandardCaches(long standardId) {
        standardCacheUtil.clearStandardCache();
        standardCacheUtil.clearStandardDetailCache(standardId);
        overviewCacheUtil.clearStandardOverviewCache();
    }

    private ScoringStandardVO createStandardWithOneIndicator(String prefix) {
        var request = new ScoringStandardCreateDTO().setName(shortTestName(prefix)).setIndicators(List.of(
                new ScoringStandardCreateDTO.IndicatorDTO().setName("指标").setMinScore(0).setMaxScore(15)));
        var response = scoringStandardService.createStandard(1L, request);
        assertThat(response.getCode()).isEqualTo(200);
        return response.getData();
    }

    private static int businessCode(Supplier<ResponseVO<?>> request) {
        try {
            return request.get().getCode();
        } catch (BusinessException exception) {
            return exception.getCode();
        }
    }

    private static String shortTestName(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 12);
    }

    @Test
    @DisplayName("IT-SS-01: 创建打分标准完整流程（含分类和指标）")
    void createStandardWithCategories() {
        // 准备请求 - 使用 super_admin 用户 ID（需数据库中存在）
        Long adminUserId = 1L;

        ScoringStandardCreateDTO request = new ScoringStandardCreateDTO();
        request.setName("集成测试-标准-" + System.currentTimeMillis());

        // 分类1
        ScoringStandardCreateDTO.CategoryDTO cat1 = new ScoringStandardCreateDTO.CategoryDTO();
        cat1.setName("功能完整性");
        cat1.setDescription("评估功能完成度");
        ScoringStandardCreateDTO.IndicatorDTO ind1 = new ScoringStandardCreateDTO.IndicatorDTO();
        ind1.setName("核心功能覆盖率");
        ind1.setDescription("核心功能是否完整实现");
        ind1.setMinScore(0);
        ind1.setMaxScore(40);
        ScoringStandardCreateDTO.IndicatorDTO ind2 = new ScoringStandardCreateDTO.IndicatorDTO();
        ind2.setName("边缘情况处理");
        ind2.setDescription("边界条件和异常处理");
        ind2.setMinScore(0);
        ind2.setMaxScore(20);
        cat1.setIndicators(List.of(ind1, ind2));

        // 分类2
        ScoringStandardCreateDTO.CategoryDTO cat2 = new ScoringStandardCreateDTO.CategoryDTO();
        cat2.setName("性能表现");
        cat2.setDescription("运行时性能指标");
        ScoringStandardCreateDTO.IndicatorDTO ind3 = new ScoringStandardCreateDTO.IndicatorDTO();
        ind3.setName("响应时间");
        ind3.setMinScore(0);
        ind3.setMaxScore(30);
        cat2.setIndicators(List.of(ind3));

        request.setCategories(List.of(cat1, cat2));

        // 执行
        ResponseVO<ScoringStandardVO> response = scoringStandardService.createStandard(adminUserId, request);

        // 验证
        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getData()).isNotNull();
        assertThat(response.getData().getName()).isEqualTo(request.getName());
        assertThat(response.getData().getCategories()).hasSize(2);
        assertThat(response.getData().getIndicators()).hasSize(3);

        // 验证数据库写入
        ScoringStandard savedStandard = standardMapper.selectByName(request.getName());
        assertThat(savedStandard).isNotNull();
        assertThat(savedStandard.getCreatorId()).isEqualTo(adminUserId);

        var savedCategories = categoryMapper.selectByStandardId(savedStandard.getId());
        assertThat(savedCategories).hasSize(2);

        var savedIndicators = indicatorMapper.selectByStandardId(savedStandard.getId());
        assertThat(savedIndicators).hasSize(3);
    }

    @Test
    @DisplayName("IT-SS-02: 查询打分标准列表 - 分页正确")
    void getStandardListShouldPaginate() {
        Long adminUserId = 1L;

        ScoringStandardQueryDTO query = new ScoringStandardQueryDTO();
        query.setPage(1);
        query.setSize(5);

        ResponseVO<ScoringStandardPageVO> response = scoringStandardService.getStandardList(adminUserId, query);

        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getData()).isNotNull();
        assertThat(response.getData().getPage()).isEqualTo(1);
        assertThat(response.getData().getSize()).isEqualTo(5);
        assertThat(response.getData().getList()).isNotNull();
    }

    @Test
    @DisplayName("IT-SS-03: 查询标准详情 - 包含分类和指标")
    void getStandardDetailShouldIncludeCategories() {
        Long adminUserId = 1L;

        // 先创建一个标准
        ScoringStandardCreateDTO request = new ScoringStandardCreateDTO();
        request.setName("详情测试标准-" + System.currentTimeMillis());
        ScoringStandardCreateDTO.CategoryDTO cat = new ScoringStandardCreateDTO.CategoryDTO();
        cat.setName("分类1");
        ScoringStandardCreateDTO.IndicatorDTO ind = new ScoringStandardCreateDTO.IndicatorDTO();
        ind.setName("指标1");
        ind.setMinScore(0);
        ind.setMaxScore(100);
        cat.setIndicators(List.of(ind));
        request.setCategories(List.of(cat));

        ResponseVO<ScoringStandardVO> createResponse = scoringStandardService.createStandard(adminUserId, request);
        Long standardId = createResponse.getData().getId();

        // 查询详情
        ResponseVO<ScoringStandardVO> detailResponse = scoringStandardService.getStandardDetail(adminUserId, standardId);

        assertThat(detailResponse.getCode()).isEqualTo(200);
        assertThat(detailResponse.getData().getName()).isEqualTo(request.getName());
        assertThat(detailResponse.getData().getCategories()).hasSize(1);
        assertThat(detailResponse.getData().getIndicators()).hasSize(1);
    }

    @Test
    @DisplayName("IT-SS-04: 编辑打分标准 - 添加新分类并删除旧分类")
    void updateStandardShouldHandleCategoryChanges() {
        Long adminUserId = 1L;

        // 先创建
        ScoringStandardCreateDTO createReq = new ScoringStandardCreateDTO();
        createReq.setName("编辑测试标准-" + System.currentTimeMillis());
        ScoringStandardCreateDTO.CategoryDTO cat1 = new ScoringStandardCreateDTO.CategoryDTO();
        cat1.setName("旧分类");
        ScoringStandardCreateDTO.IndicatorDTO oldInd = new ScoringStandardCreateDTO.IndicatorDTO();
        oldInd.setName("旧指标");
        oldInd.setMinScore(0);
        oldInd.setMaxScore(50);
        cat1.setIndicators(List.of(oldInd));
        createReq.setCategories(List.of(cat1));

        ResponseVO<ScoringStandardVO> createResp = scoringStandardService.createStandard(adminUserId, createReq);
        Long standardId = createResp.getData().getId();

        // 编辑：只保留一个分类（旧分类被删除）
        ScoringStandardUpdateDTO updateReq = new ScoringStandardUpdateDTO();
        updateReq.setName("编辑后标准名-" + System.currentTimeMillis());
        ScoringStandardUpdateDTO.CategoryDTO newCat = new ScoringStandardUpdateDTO.CategoryDTO();
        newCat.setName("新分类");
        ScoringStandardUpdateDTO.IndicatorDTO newInd = new ScoringStandardUpdateDTO.IndicatorDTO();
        newInd.setName("新指标");
        newInd.setMinScore(0);
        newInd.setMaxScore(100);
        newCat.setIndicators(List.of(newInd));
        updateReq.setCategories(List.of(newCat));

        ResponseVO<Void> updateResp = scoringStandardService.updateStandard(adminUserId, standardId, updateReq);

        assertThat(updateResp.getCode()).isEqualTo(200);

        // 验证编辑结果
        ResponseVO<ScoringStandardVO> detailResp = scoringStandardService.getStandardDetail(adminUserId, standardId);
        assertThat(detailResp.getData().getName()).isEqualTo(updateReq.getName());
        assertThat(detailResp.getData().getCategories()).hasSize(1);
        assertThat(detailResp.getData().getCategories().get(0).getName()).isEqualTo("新分类");
        assertThat(detailResp.getData().getIndicators()).hasSize(1);
        assertThat(categoryMapper.selectByStandardId(standardId))
                .extracting(category -> category.getName()).containsExactly("新分类");
        assertThat(indicatorMapper.selectByStandardId(standardId))
                .extracting(indicator -> indicator.getName()).containsExactly("新指标");
    }

    @Test
    @DisplayName("IT-SS-05: 非管理员创建标准 → 403")
    void nonAdminShouldForbidden() {
        Long reviewerUserId = 3L; // reviewer 用户

        ScoringStandardCreateDTO request = new ScoringStandardCreateDTO();
        request.setName("未经授权的标准");

        ResponseVO<ScoringStandardVO> response = scoringStandardService.createStandard(reviewerUserId, request);

        assertThat(response.getCode()).isEqualTo(403);
    }

    @Test
    @DisplayName("IT-SS-06: 缓存穿透防护 - 查询不存在的ID")
    void getNonExistentStandardShouldHandleCachePenetration() {
        Long adminUserId = 1L;
        Long nonExistentId = 99999L;

        // 第一次查询 - 应返回 404 并写入空值缓存
        ResponseVO<ScoringStandardVO> firstQuery = scoringStandardService.getStandardDetail(adminUserId, nonExistentId);
        assertThat(firstQuery.getCode()).isEqualTo(404);

        // 第二次查询 - 空值缓存命中，不再查询数据库
        ResponseVO<ScoringStandardVO> secondQuery = scoringStandardService.getStandardDetail(adminUserId, nonExistentId);
        assertThat(secondQuery.getCode()).isEqualTo(404);
    }
}
