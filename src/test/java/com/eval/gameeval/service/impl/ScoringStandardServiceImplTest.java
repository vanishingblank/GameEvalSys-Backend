package com.eval.gameeval.service.impl;

import com.eval.gameeval.mapper.ScoringIndicatorCategoryMapper;
import com.eval.gameeval.mapper.ScoringIndicatorMapper;
import com.eval.gameeval.mapper.ScoringStandardMapper;
import com.eval.gameeval.mapper.UserMapper;
import com.eval.gameeval.models.DTO.Scoring.ScoringStandardCreateDTO;
import com.eval.gameeval.models.DTO.Scoring.ScoringStandardQueryDTO;
import com.eval.gameeval.models.DTO.Scoring.ScoringStandardUpdateDTO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.ScoringStandardOverviewVO;
import com.eval.gameeval.models.VO.ScoringStandardPageVO;
import com.eval.gameeval.models.VO.ScoringStandardVO;
import com.eval.gameeval.models.entity.ScoringIndicator;
import com.eval.gameeval.models.entity.ScoringIndicatorCategory;
import com.eval.gameeval.models.entity.ScoringStandard;
import com.eval.gameeval.models.entity.User;
import com.eval.gameeval.util.OverviewCacheUtil;
import com.eval.gameeval.util.StandardCacheUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * ScoringStandardServiceImpl 单元测试
 * 覆盖黑盒（输入输出）和白盒（分支路径、异常处理）
 */
@ExtendWith(MockitoExtension.class)
class ScoringStandardServiceImplTest {

    @Mock
    private ScoringStandardMapper standardMapper;

    @Mock
    private ScoringIndicatorMapper indicatorMapper;

    @Mock
    private ScoringIndicatorCategoryMapper categoryMapper;

    @Mock
    private UserMapper userMapper;

    @Mock
    private StandardCacheUtil standardCacheUtil;

    @Mock
    private OverviewCacheUtil overviewCacheUtil;

    @InjectMocks
    private ScoringStandardServiceImpl scoringStandardService;

    private User adminUser;
    private User superAdminUser;
    private User normalUser;
    private ScoringStandard standard;

    @BeforeEach
    void setUp() {
        adminUser = new User();
        adminUser.setId(1L);
        adminUser.setUsername("admin");
        adminUser.setRole("admin");

        superAdminUser = new User();
        superAdminUser.setId(2L);
        superAdminUser.setUsername("super_admin");
        superAdminUser.setRole("super_admin");

        normalUser = new User();
        normalUser.setId(3L);
        normalUser.setUsername("reviewer");
        normalUser.setRole("reviewer");

        standard = new ScoringStandard();
        standard.setId(100L);
        standard.setName("测试标准");
        standard.setCreatorId(1L);
        standard.setCreateTime(LocalDateTime.now());
        standard.setUpdateTime(LocalDateTime.now());
    }

    // ==========================================
    // 【黑盒测试】createStandard - 创建打分标准
    // ==========================================

    @Nested
    @DisplayName("黑盒测试：createStandard")
    class CreateStandard {

        @Test
        @DisplayName("管理员创建标准成功 → 返回200")
        void adminCreateStandardShouldSucceed() {
            when(userMapper.selectById(1L)).thenReturn(adminUser);
            when(standardMapper.selectByName("新标准")).thenReturn(null);
            when(standardMapper.insert(any(ScoringStandard.class))).thenAnswer(inv -> {
                ScoringStandard s = inv.getArgument(0);
                s.setId(100L);
                return 1;
            });
            when(categoryMapper.insert(any(ScoringIndicatorCategory.class))).thenReturn(1);
            when(indicatorMapper.insert(any(ScoringIndicator.class))).thenReturn(1);
            when(categoryMapper.selectByStandardId(100L)).thenReturn(List.of());
            when(indicatorMapper.selectByStandardId(100L)).thenReturn(List.of());

            ScoringStandardCreateDTO request = new ScoringStandardCreateDTO();
            request.setName("新标准");
            ScoringStandardCreateDTO.CategoryDTO cat = new ScoringStandardCreateDTO.CategoryDTO();
            cat.setName("分类1");
            cat.setDescription("分类描述");
            ScoringStandardCreateDTO.IndicatorDTO ind = new ScoringStandardCreateDTO.IndicatorDTO();
            ind.setName("指标1");
            ind.setMinScore(0);
            ind.setMaxScore(100);
            cat.setIndicators(List.of(ind));
            request.setCategories(List.of(cat));

            ResponseVO<ScoringStandardVO> result = scoringStandardService.createStandard(1L, request);

            assertThat(result.getCode()).isEqualTo(200);
            assertThat(result.getData()).isNotNull();
            verify(standardCacheUtil).clearStandardCache();
            verify(overviewCacheUtil).clearStandardOverviewCache();
        }

        @Test
        @DisplayName("Token无效 → 返回401")
        void nullUserIdShouldReturn401() {
            ResponseVO<ScoringStandardVO> result = scoringStandardService.createStandard(null, new ScoringStandardCreateDTO());
            assertThat(result.getCode()).isEqualTo(401);
        }

        @Test
        @DisplayName("用户不存在 → 返回401")
        void nonExistentUserShouldReturn401() {
            when(userMapper.selectById(99L)).thenReturn(null);
            ResponseVO<ScoringStandardVO> result = scoringStandardService.createStandard(99L, new ScoringStandardCreateDTO());
            assertThat(result.getCode()).isEqualTo(401);
        }

        @Test
        @DisplayName("非管理员创建标准 → 返回403")
        void nonAdminShouldReturn403() {
            when(userMapper.selectById(3L)).thenReturn(normalUser);
            ResponseVO<ScoringStandardVO> result = scoringStandardService.createStandard(3L, new ScoringStandardCreateDTO());
            assertThat(result.getCode()).isEqualTo(403);
        }

        @Test
        @DisplayName("标准名称已存在 → 返回400")
        void duplicateNameShouldReturn400() {
            when(userMapper.selectById(1L)).thenReturn(adminUser);
            when(standardMapper.selectByName("已存在")).thenReturn(standard);

            ScoringStandardCreateDTO request = new ScoringStandardCreateDTO();
            request.setName("已存在");
            ResponseVO<ScoringStandardVO> result = scoringStandardService.createStandard(1L, request);

            assertThat(result.getCode()).isEqualTo(400);
            assertThat(result.getMessage()).contains("已存在");
        }

        @Test
        @DisplayName("分类为空 → 返回400")
        void emptyCategoriesShouldReturn400() {
            when(userMapper.selectById(1L)).thenReturn(adminUser);
            when(standardMapper.selectByName("新标准")).thenReturn(null);

            ScoringStandardCreateDTO request = new ScoringStandardCreateDTO();
            request.setName("新标准");
            request.setCategories(new ArrayList<>());

            ResponseVO<ScoringStandardVO> result = scoringStandardService.createStandard(1L, request);
            assertThat(result.getCode()).isEqualTo(400);
            assertThat(result.getMessage()).contains("不能为空");
        }

        @Test
        @DisplayName("分类名称为空 → 返回400")
        void emptyCategoryNameShouldReturn400() {
            when(userMapper.selectById(1L)).thenReturn(adminUser);
            when(standardMapper.selectByName("新标准")).thenReturn(null);

            ScoringStandardCreateDTO request = new ScoringStandardCreateDTO();
            request.setName("新标准");
            ScoringStandardCreateDTO.CategoryDTO cat = new ScoringStandardCreateDTO.CategoryDTO();
            cat.setName("");
            cat.setIndicators(List.of(new ScoringStandardCreateDTO.IndicatorDTO()));
            request.setCategories(List.of(cat));

            ResponseVO<ScoringStandardVO> result = scoringStandardService.createStandard(1L, request);
            assertThat(result.getCode()).isEqualTo(400);
            assertThat(result.getMessage()).contains("分类名称不能为空");
        }

        @Test
        @DisplayName("指标名称为空 → 返回400")
        void emptyIndicatorNameShouldReturn400() {
            when(userMapper.selectById(1L)).thenReturn(adminUser);
            when(standardMapper.selectByName("新标准")).thenReturn(null);

            ScoringStandardCreateDTO request = new ScoringStandardCreateDTO();
            request.setName("新标准");
            ScoringStandardCreateDTO.CategoryDTO cat = new ScoringStandardCreateDTO.CategoryDTO();
            cat.setName("分类1");
            ScoringStandardCreateDTO.IndicatorDTO ind = new ScoringStandardCreateDTO.IndicatorDTO();
            ind.setName("");
            cat.setIndicators(List.of(ind));
            request.setCategories(List.of(cat));

            ResponseVO<ScoringStandardVO> result = scoringStandardService.createStandard(1L, request);
            assertThat(result.getCode()).isEqualTo(400);
            assertThat(result.getMessage()).contains("指标名称不能为空");
        }

        @Test
        @DisplayName("没有分类但有indicators → 自动创建默认分类")
        void indicatorsWithoutCategoriesShouldCreateDefaultCategory() {
            when(userMapper.selectById(1L)).thenReturn(adminUser);
            when(standardMapper.selectByName("新标准")).thenReturn(null);
            when(standardMapper.insert(any(ScoringStandard.class))).thenAnswer(inv -> {
                ScoringStandard s = inv.getArgument(0);
                s.setId(100L);
                return 1;
            });
            when(categoryMapper.insert(any(ScoringIndicatorCategory.class))).thenReturn(1);
            when(indicatorMapper.insert(any(ScoringIndicator.class))).thenReturn(1);
            when(categoryMapper.selectByStandardId(100L)).thenReturn(List.of());
            when(indicatorMapper.selectByStandardId(100L)).thenReturn(List.of());

            ScoringStandardCreateDTO request = new ScoringStandardCreateDTO();
            request.setName("新标准");
            ScoringStandardCreateDTO.IndicatorDTO ind = new ScoringStandardCreateDTO.IndicatorDTO();
            ind.setName("指标1");
            ind.setMinScore(0);
            ind.setMaxScore(100);
            request.setIndicators(List.of(ind));

            ResponseVO<ScoringStandardVO> result = scoringStandardService.createStandard(1L, request);
            assertThat(result.getCode()).isEqualTo(200);
        }
    }

    // ==========================================
    // 【黑盒+白盒测试】getStandardList - 查询标准列表
    // ==========================================

    @Nested
    @DisplayName("黑盒测试：getStandardList")
    class GetStandardList {

        @Test
        @DisplayName("Token无效 → 返回401")
        void nullUserIdShouldReturn401() {
            ResponseVO<ScoringStandardPageVO> result = scoringStandardService.getStandardList(null, new ScoringStandardQueryDTO());
            assertThat(result.getCode()).isEqualTo(401);
        }

        @Test
        @DisplayName("默认分页参数 → 返回第一页10条")
        void defaultPagination() {
            when(standardCacheUtil.getStandardListCache()).thenReturn(null);
            when(standardMapper.selectAll()).thenReturn(List.of(standard));
            when(categoryMapper.selectByStandardId(100L)).thenReturn(List.of());
            when(indicatorMapper.selectByStandardId(100L)).thenReturn(List.of());

            ResponseVO<ScoringStandardPageVO> result = scoringStandardService.getStandardList(1L, null);

            assertThat(result.getCode()).isEqualTo(200);
            assertThat(result.getData().getPage()).isEqualTo(1);
            assertThat(result.getData().getSize()).isEqualTo(10);
            assertThat(result.getData().getTotal()).isEqualTo(1);
            assertThat(result.getData().getList()).hasSize(1);
            verify(standardCacheUtil).cacheStandardList(anyList());
        }

        @Test
        @DisplayName("缓存命中 → 从缓存返回")
        void cacheHitShouldReturnFromCache() {
            ScoringStandardVO cachedVo = new ScoringStandardVO();
            cachedVo.setId(100L);
            cachedVo.setName("缓存标准");
            when(standardCacheUtil.getStandardListCache()).thenReturn(List.of(cachedVo));

            ResponseVO<ScoringStandardPageVO> result = scoringStandardService.getStandardList(1L, new ScoringStandardQueryDTO());

            assertThat(result.getCode()).isEqualTo(200);
            assertThat(result.getData().getTotal()).isEqualTo(1);
            verify(standardMapper, never()).selectAll();
        }

        @Test
        @DisplayName("关键字过滤 → 返回匹配的结果")
        void keywordFilter() {
            ScoringStandard s1 = new ScoringStandard();
            s1.setId(1L);
            s1.setName("游戏评测标准");
            ScoringStandard s2 = new ScoringStandard();
            s2.setId(2L);
            s2.setName("代码质量评分");

            when(standardCacheUtil.getStandardListCache()).thenReturn(null);
            when(standardMapper.selectAll()).thenReturn(List.of(s1, s2));
            when(categoryMapper.selectByStandardId(anyLong())).thenReturn(List.of());
            when(indicatorMapper.selectByStandardId(anyLong())).thenReturn(List.of());

            ScoringStandardQueryDTO query = new ScoringStandardQueryDTO();
            query.setKeyWords("游戏");
            query.setPage(1);
            query.setSize(10);

            ResponseVO<ScoringStandardPageVO> result = scoringStandardService.getStandardList(1L, query);

            assertThat(result.getCode()).isEqualTo(200);
            assertThat(result.getData().getTotal()).isEqualTo(1);
            assertThat(result.getData().getList().get(0).getName()).contains("游戏");
        }

        @Test
        @DisplayName("关键字为空 → 返回全部")
        void nullKeywordShouldReturnAll() {
            when(standardCacheUtil.getStandardListCache()).thenReturn(null);
            when(standardMapper.selectAll()).thenReturn(List.of(standard));
            when(categoryMapper.selectByStandardId(100L)).thenReturn(List.of());
            when(indicatorMapper.selectByStandardId(100L)).thenReturn(List.of());

            ScoringStandardQueryDTO query = new ScoringStandardQueryDTO();
            query.setKeyWords(null);

            ResponseVO<ScoringStandardPageVO> result = scoringStandardService.getStandardList(1L, query);

            assertThat(result.getCode()).isEqualTo(200);
            assertThat(result.getData().getTotal()).isEqualTo(1);
        }
    }

    // ==========================================
    // 【白盒测试】getStandardDetail - 缓存穿透防护
    // ==========================================

    @Nested
    @DisplayName("白盒测试：getStandardDetail（缓存穿透防护）")
    class GetStandardDetail {

        @Test
        @DisplayName("Token无效 → 401")
        void nullUserIdShouldReturn401() {
            ResponseVO<ScoringStandardVO> result = scoringStandardService.getStandardDetail(null, 100L);
            assertThat(result.getCode()).isEqualTo(401);
        }

        @Test
        @DisplayName("空值缓存命中 → 返回404（缓存穿透防护）")
        void nullCacheHitShouldReturn404() {
            when(standardCacheUtil.isNullCached(100L)).thenReturn(true);

            ResponseVO<ScoringStandardVO> result = scoringStandardService.getStandardDetail(1L, 100L);

            assertThat(result.getCode()).isEqualTo(404);
            verify(standardMapper, never()).selectById(anyLong());
        }

        @Test
        @DisplayName("缓存命中 → 从缓存返回")
        void cacheHitShouldReturnFromCache() {
            when(standardCacheUtil.isNullCached(100L)).thenReturn(false);
            ScoringStandardVO cached = new ScoringStandardVO();
            cached.setId(100L);
            cached.setName("缓存数据");
            when(standardCacheUtil.getStandardDetailCache(100L)).thenReturn(cached);

            ResponseVO<ScoringStandardVO> result = scoringStandardService.getStandardDetail(1L, 100L);

            assertThat(result.getCode()).isEqualTo(200);
            assertThat(result.getData().getName()).isEqualTo("缓存数据");
            verify(standardMapper, never()).selectById(anyLong());
        }

        @Test
        @DisplayName("标准不存在 → 写入空值缓存并返回404")
        void notFoundShouldCacheNull() {
            when(standardCacheUtil.isNullCached(100L)).thenReturn(false);
            when(standardCacheUtil.getStandardDetailCache(100L)).thenReturn(null);
            when(standardMapper.selectById(100L)).thenReturn(null);

            ResponseVO<ScoringStandardVO> result = scoringStandardService.getStandardDetail(1L, 100L);

            assertThat(result.getCode()).isEqualTo(404);
            verify(standardCacheUtil).cacheNull(100L);
        }

        @Test
        @DisplayName("标准存在 → 返回详情")
        void standardExistsShouldReturnDetail() {
            when(standardCacheUtil.isNullCached(100L)).thenReturn(false);
            when(standardCacheUtil.getStandardDetailCache(100L)).thenReturn(null);
            when(standardMapper.selectById(100L)).thenReturn(standard);
            when(categoryMapper.selectByStandardId(100L)).thenReturn(List.of());
            when(indicatorMapper.selectByStandardId(100L)).thenReturn(List.of());

            ResponseVO<ScoringStandardVO> result = scoringStandardService.getStandardDetail(1L, 100L);

            assertThat(result.getCode()).isEqualTo(200);
            assertThat(result.getData().getId()).isEqualTo(100L);
            assertThat(result.getData().getName()).isEqualTo("测试标准");
            verify(standardCacheUtil).cacheStandardDetail(eq(100L), any());
        }
    }

    // ==========================================
    // 【白盒测试】updateStandard - 编辑分数标准
    // ==========================================

    @Nested
    @DisplayName("白盒测试：updateStandard（分支覆盖）")
    class UpdateStandard {

        @Test
        @DisplayName("Token无效 → 401")
        void nullUserIdShouldReturn401() {
            ResponseVO<Void> result = scoringStandardService.updateStandard(null, 100L, new ScoringStandardUpdateDTO());
            assertThat(result.getCode()).isEqualTo(401);
        }

        @Test
        @DisplayName("非管理员编辑 → 403")
        void nonAdminShouldReturn403() {
            when(userMapper.selectById(3L)).thenReturn(normalUser);
            ResponseVO<Void> result = scoringStandardService.updateStandard(3L, 100L, new ScoringStandardUpdateDTO());
            assertThat(result.getCode()).isEqualTo(403);
        }

        @Test
        @DisplayName("标准不存在 → 404")
        void nonExistentStandardShouldReturn404() {
            when(userMapper.selectById(1L)).thenReturn(adminUser);
            when(standardMapper.selectById(999L)).thenReturn(null);

            ResponseVO<Void> result = scoringStandardService.updateStandard(1L, 999L, new ScoringStandardUpdateDTO());
            assertThat(result.getCode()).isEqualTo(404);
        }

        @Test
        @DisplayName("更新名称 → 新旧名称不冲突则成功")
        void updateNameSuccessfully() {
            when(userMapper.selectById(1L)).thenReturn(adminUser);
            when(standardMapper.selectById(100L)).thenReturn(standard);

            ScoringStandardUpdateDTO request = new ScoringStandardUpdateDTO();
            request.setName("新标准名");

            ResponseVO<Void> result = scoringStandardService.updateStandard(1L, 100L, request);

            assertThat(result.getCode()).isEqualTo(200);
            verify(standardMapper).updateById(any());
        }

        @Test
        @DisplayName("更新名称为已存在的其他标准名 → 400")
        void updateToDuplicateNameShouldReturn400() {
            when(userMapper.selectById(1L)).thenReturn(adminUser);
            when(standardMapper.selectById(100L)).thenReturn(standard);

            ScoringStandard existing = new ScoringStandard();
            existing.setId(200L);
            existing.setName("已存在名称");
            when(standardMapper.selectByName("已存在名称")).thenReturn(existing);

            ScoringStandardUpdateDTO request = new ScoringStandardUpdateDTO();
            request.setName("已存在名称");

            ResponseVO<Void> result = scoringStandardService.updateStandard(1L, 100L, request);

            assertThat(result.getCode()).isEqualTo(400);
            assertThat(result.getMessage()).contains("已存在");
        }

        @Test
        @DisplayName("更新分类 → 添加新分类和指标")
        void updateWithNewCategory() {
            when(userMapper.selectById(1L)).thenReturn(adminUser);
            when(standardMapper.selectById(100L)).thenReturn(standard);
            when(standardMapper.selectByName("新标准名")).thenReturn(null);
            when(categoryMapper.selectByStandardId(100L)).thenReturn(List.of());
            when(indicatorMapper.selectByStandardId(100L)).thenReturn(List.of());

            ScoringStandardUpdateDTO request = new ScoringStandardUpdateDTO();
            request.setName("新标准名");
            ScoringStandardUpdateDTO.CategoryDTO cat = new ScoringStandardUpdateDTO.CategoryDTO();
            cat.setName("新分类");
            ScoringStandardUpdateDTO.IndicatorDTO ind = new ScoringStandardUpdateDTO.IndicatorDTO();
            ind.setName("新指标");
            ind.setMinScore(0);
            ind.setMaxScore(10);
            cat.setIndicators(List.of(ind));
            request.setCategories(List.of(cat));

            ResponseVO<Void> result = scoringStandardService.updateStandard(1L, 100L, request);

            assertThat(result.getCode()).isEqualTo(200);
            verify(categoryMapper).insert(any(ScoringIndicatorCategory.class));
            verify(indicatorMapper).insert(any(ScoringIndicator.class));
            verify(standardCacheUtil).clearStandardCache();
            verify(standardCacheUtil).clearStandardDetailCache(100L);
        }

        @Test
        @DisplayName("更新分类名称为空 → 400")
        void emptyCategoryNameShouldReturn400() {
            when(userMapper.selectById(1L)).thenReturn(adminUser);
            when(standardMapper.selectById(100L)).thenReturn(standard);

            ScoringStandardUpdateDTO request = new ScoringStandardUpdateDTO();
            request.setName("新标准名");
            ScoringStandardUpdateDTO.CategoryDTO cat = new ScoringStandardUpdateDTO.CategoryDTO();
            cat.setName("");
            request.setCategories(List.of(cat));

            ResponseVO<Void> result = scoringStandardService.updateStandard(1L, 100L, request);

            assertThat(result.getCode()).isEqualTo(400);
            assertThat(result.getMessage()).contains("分类名称不能为空");
        }
    }

    // ==========================================
    // 【白盒测试】getStandardOverview
    // ==========================================

    @Nested
    @DisplayName("白盒测试：getStandardOverview")
    class GetStandardOverview {

        @Test
        @DisplayName("Token无效 → 401")
        void nullUserIdShouldReturn401() {
            ResponseVO<ScoringStandardOverviewVO> result = scoringStandardService.getStandardOverview(null);
            assertThat(result.getCode()).isEqualTo(401);
        }

        @Test
        @DisplayName("非管理员 → 403")
        void nonAdminShouldReturn403() {
            when(userMapper.selectById(3L)).thenReturn(normalUser);
            ResponseVO<ScoringStandardOverviewVO> result = scoringStandardService.getStandardOverview(3L);
            assertThat(result.getCode()).isEqualTo(403);
        }

        @Test
        @DisplayName("缓存命中 → 从缓存返回")
        void cacheHitShouldReturnFromCache() {
            when(userMapper.selectById(1L)).thenReturn(adminUser);
            ScoringStandardOverviewVO cached = new ScoringStandardOverviewVO()
                    .setTotalStandards(10L).setEnabledStandards(5L);
            when(overviewCacheUtil.getStandardOverviewCache()).thenReturn(cached);

            ResponseVO<ScoringStandardOverviewVO> result = scoringStandardService.getStandardOverview(1L);

            assertThat(result.getCode()).isEqualTo(200);
            assertThat(result.getData().getTotalStandards()).isEqualTo(10);
            verify(standardMapper, never()).selectStandardOverview();
        }

        @Test
        @DisplayName("缓存未命中 → 查询数据库")
        void cacheMissShouldQueryDb() {
            when(userMapper.selectById(1L)).thenReturn(adminUser);
            when(overviewCacheUtil.getStandardOverviewCache()).thenReturn(null);
            when(standardMapper.selectStandardOverview()).thenReturn(
                    Map.of("totalStandards", 5L, "enabledStandards", 3L));

            ResponseVO<ScoringStandardOverviewVO> result = scoringStandardService.getStandardOverview(1L);

            assertThat(result.getCode()).isEqualTo(200);
            assertThat(result.getData().getTotalStandards()).isEqualTo(5);
            assertThat(result.getData().getEnabledStandards()).isEqualTo(3);
            verify(overviewCacheUtil).cacheStandardOverview(any());
        }

        @Test
        @DisplayName("数据库返回null → 默认0")
        void dbReturnsNullShouldDefaultToZero() {
            when(userMapper.selectById(1L)).thenReturn(adminUser);
            when(overviewCacheUtil.getStandardOverviewCache()).thenReturn(null);
            when(standardMapper.selectStandardOverview()).thenReturn(null);

            ResponseVO<ScoringStandardOverviewVO> result = scoringStandardService.getStandardOverview(1L);

            assertThat(result.getCode()).isEqualTo(200);
            assertThat(result.getData().getTotalStandards()).isZero();
            assertThat(result.getData().getEnabledStandards()).isZero();
        }
    }

    // ==========================================
    // 【白盒测试】异常处理覆盖
    // ==========================================

    @Nested
    @DisplayName("白盒测试：异常处理覆盖")
    class ExceptionHandling {

        @Test
        @DisplayName("createStandard 抛出异常 → 500")
        void createStandardExceptionShouldReturn500() {
            when(userMapper.selectById(1L)).thenReturn(adminUser);
            when(standardMapper.selectByName(anyString())).thenThrow(new RuntimeException("DB error"));

            ScoringStandardCreateDTO request = new ScoringStandardCreateDTO();
            request.setName("标准");
            ScoringStandardCreateDTO.CategoryDTO cat = new ScoringStandardCreateDTO.CategoryDTO();
            cat.setName("分类");
            ScoringStandardCreateDTO.IndicatorDTO ind = new ScoringStandardCreateDTO.IndicatorDTO();
            ind.setName("指标");
            cat.setIndicators(List.of(ind));
            request.setCategories(List.of(cat));

            ResponseVO<ScoringStandardVO> result = scoringStandardService.createStandard(1L, request);

            assertThat(result.getCode()).isEqualTo(500);
            assertThat(result.getMessage()).contains("创建失败");
        }

        @Test
        @DisplayName("getStandardList 抛出异常 → 500")
        void getStandardListExceptionShouldReturn500() {
            when(standardCacheUtil.getStandardListCache()).thenThrow(new RuntimeException("Redis error"));

            ResponseVO<ScoringStandardPageVO> result = scoringStandardService.getStandardList(1L, new ScoringStandardQueryDTO());

            assertThat(result.getCode()).isEqualTo(500);
        }
    }
}
