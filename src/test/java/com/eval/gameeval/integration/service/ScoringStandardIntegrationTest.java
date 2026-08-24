package com.eval.gameeval.integration.service;

import com.eval.gameeval.integration.BaseIntegrationTest;
import com.eval.gameeval.mapper.ScoringIndicatorCategoryMapper;
import com.eval.gameeval.mapper.ScoringIndicatorMapper;
import com.eval.gameeval.mapper.ScoringStandardMapper;
import com.eval.gameeval.models.DTO.Scoring.ScoringStandardCreateDTO;
import com.eval.gameeval.models.DTO.Scoring.ScoringStandardQueryDTO;
import com.eval.gameeval.models.DTO.Scoring.ScoringStandardUpdateDTO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.ScoringStandardPageVO;
import com.eval.gameeval.models.VO.ScoringStandardVO;
import com.eval.gameeval.models.entity.ScoringStandard;
import com.eval.gameeval.service.IScoringStandardService;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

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
