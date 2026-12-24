package com.eval.gameeval.service.impl;

import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.mapper.ScoringIndicatorCategoryMapper;
import com.eval.gameeval.mapper.ScoringIndicatorMapper;
import com.eval.gameeval.mapper.ScoringStandardMapper;
import com.eval.gameeval.mapper.UserMapper;
import com.eval.gameeval.models.DTO.Scoring.RubricLevel;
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
import com.eval.gameeval.service.IScoringStandardService;
import com.eval.gameeval.util.OverviewCacheUtil;
import com.eval.gameeval.util.RedisKeyUtil;
import com.eval.gameeval.util.StandardCacheUtil;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
public class ScoringStandardServiceImpl implements IScoringStandardService {
    @Resource
    private ScoringStandardMapper standardMapper;

    @Resource
    private ScoringIndicatorMapper indicatorMapper;

    @Resource
    private ScoringIndicatorCategoryMapper categoryMapper;

    @Resource
    private UserMapper userMapper;

    @Resource
    private StandardCacheUtil standardCacheUtil;

    @Resource
    private OverviewCacheUtil overviewCacheUtil;

    @Value("${app.time-zone:Asia/Shanghai}")
    private String appTimeZone = "Asia/Shanghai";

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ResponseVO<ScoringStandardVO> createStandard(Long currentUserId, ScoringStandardCreateDTO request) {
        if (currentUserId == null) {
            return ResponseVO.unauthorized("Token无效，请重新登录");
        }

        User currentUser = userMapper.selectById(currentUserId);
        if (currentUser == null) {
            return ResponseVO.unauthorized("用户不存在");
        }
        if (!isAdmin(currentUser)) {
            return ResponseVO.forbidden("权限不足，只有管理员可以创建打分标准");
        }

        String standardName = requireName(request.getName(), "打分标准名称");
        if (standardMapper.selectByName(standardName) != null) {
            return ResponseVO.badRequest("打分标准名称 \"" + standardName + "\" 已存在");
        }

        LocalDateTime now = currentTime();
        var categories = prepareCreateTree(buildCreateCategories(request), now);
        ScoringStandard standard = new ScoringStandard()
                .setCreatorId(currentUserId)
                .setName(standardName)
                .setCreateTime(now)
                .setUpdateTime(now);
        standardMapper.insert(standard);
        writeCategories(standard.getId(), categories);

        List<ScoringIndicatorCategory> savedCategories = categoryMapper.selectByStandardId(standard.getId());
        List<ScoringIndicator> savedIndicators = indicatorMapper.selectByStandardId(standard.getId());
        ScoringStandardVO responseVO = buildStandardVO(standard, savedCategories, savedIndicators);

        invalidateCachesAfterCommit(standard.getId());
        log.info("创建打分标准成功: standardId={}, creatorId={}", standard.getId(), currentUserId);
        return ResponseVO.success("创建成功", responseVO);
    }

    @Override
    public ResponseVO<ScoringStandardPageVO> getStandardList(Long currentUserId, ScoringStandardQueryDTO query) {
        try {
            if (currentUserId == null) {
                return ResponseVO.unauthorized("Token无效");
            }

            int page = query != null && query.getPage() != null ? query.getPage() : 1;
            int size = query != null && query.getSize() != null ? query.getSize() : 10;
            String keyWords = query != null && query.getKeyWords() != null ? query.getKeyWords().trim() : null;

            Object cache = standardCacheUtil.getStandardListCache();
            List<ScoringStandardVO> standardVOs;
            if (cache != null) {
                @SuppressWarnings("unchecked")
                List<ScoringStandardVO> cachedList = (List<ScoringStandardVO>) cache;
                standardVOs = cachedList;
                log.info("【缓存命中】获取打分标准列表: count={}", cachedList.size());
            } else {
                List<ScoringStandard> standards = standardMapper.selectAll();
                standardVOs = standards.stream().map(standard -> {
                    List<ScoringIndicatorCategory> categories = categoryMapper.selectByStandardId(standard.getId());
                    List<ScoringIndicator> indicators = indicatorMapper.selectByStandardId(standard.getId());
                    return buildStandardVO(standard, categories, indicators);
                }).collect(Collectors.toList());

                standardCacheUtil.cacheStandardList(standardVOs);
                log.info("【缓存未命中】查询数据库获取打分标准列表");
            }

            List<ScoringStandardVO> filteredStandards = standardVOs;
            if (keyWords != null && !keyWords.isEmpty()) {
                String normalizedKeyWords = keyWords.toLowerCase(Locale.ROOT);
                filteredStandards = standardVOs.stream()
                        .filter(standard -> standard.getName() != null
                                && standard.getName().toLowerCase(Locale.ROOT).contains(normalizedKeyWords))
                        .collect(Collectors.toList());
            }

            int fromIndex = Math.min((page - 1) * size, filteredStandards.size());
            int toIndex = Math.min(fromIndex + size, filteredStandards.size());
            List<ScoringStandardVO> pageList = filteredStandards.subList(fromIndex, toIndex);

            ScoringStandardPageVO pageVO = new ScoringStandardPageVO();
            pageVO.setList(pageList);
            pageVO.setTotal((long) filteredStandards.size());
            pageVO.setPage(page);
            pageVO.setSize(size);

            log.info("查询打分标准列表成功: operator={}, keyWords={}, page={}, size={}, count={}, total={}",
                    currentUserId, keyWords, page, size, pageList.size(), filteredStandards.size());

            return ResponseVO.success("查询成功", pageVO);
        } catch (Exception e) {
            log.error("查询打分标准列表异常", e);
            return ResponseVO.error("查询失败: " + e.getMessage());
        }
    }

    @Override
    public ResponseVO<ScoringStandardVO> getStandardDetail(Long currentUserId, Long standardId) {
        try {
            if (currentUserId == null) {
                return ResponseVO.unauthorized("Token无效");
            }

            if (standardCacheUtil.isNullCached(standardId)) {
                log.warn("【缓存穿透防护】查询空值缓存命中: standardId={}", standardId);
                return ResponseVO.notFound("打分标准不存在");
            }

            Object cache = standardCacheUtil.getStandardDetailCache(standardId);
            if (cache != null) {
                ScoringStandardVO cachedVO = (ScoringStandardVO) cache;
                log.info("【缓存命中】获取打分标准详情: standardId={}", standardId);
                return ResponseVO.success("查询成功", cachedVO);
            }

            ScoringStandard standard = standardMapper.selectById(standardId);
            if (standard == null) {
                standardCacheUtil.cacheNull(standardId);
                log.warn("【缓存穿透防护】写入空值缓存: standardId={}", standardId);
                return ResponseVO.notFound("打分标准不存在");
            }

            List<ScoringIndicatorCategory> categories = categoryMapper.selectByStandardId(standardId);
            List<ScoringIndicator> indicators = indicatorMapper.selectByStandardId(standardId);
            ScoringStandardVO responseVO = buildStandardVO(standard, categories, indicators);

            standardCacheUtil.cacheStandardDetail(standardId, responseVO);
            log.info("查询打分标准详情成功: standardId={}", standardId);
            return ResponseVO.success("查询成功", responseVO);
        } catch (Exception e) {
            log.error("查询打分标准详情异常: standardId={}", standardId, e);
            return ResponseVO.error("查询失败: " + e.getMessage());
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ResponseVO<Void> updateStandard(Long currentUserId, Long standardId, ScoringStandardUpdateDTO request) {
        if (currentUserId == null) {
            return ResponseVO.unauthorized("Token无效，请重新登录");
        }

        User currentUser = userMapper.selectById(currentUserId);
        if (currentUser == null) {
            return ResponseVO.unauthorized("用户不存在");
        }
        if (!isAdmin(currentUser)) {
            return ResponseVO.forbidden("权限不足，只有管理员可以编辑打分标准");
        }

        ScoringStandard standard = standardMapper.selectByIdForUpdate(standardId);
        if (standard == null) {
            return ResponseVO.notFound("打分标准不存在");
        }

        if (request.getName() != null && !request.getName().trim().isEmpty()) {
            String newName = request.getName().trim();
            ScoringStandard existingStandard = standardMapper.selectByName(newName);
            if (existingStandard != null && !existingStandard.getId().equals(standardId)) {
                return ResponseVO.badRequest("打分标准名称 \"" + newName + "\" 已存在");
            }
            standard.setName(newName);
        }

        LocalDateTime now = currentTime();
        UpdateTree tree = request.getCategories() == null
                ? null : prepareUpdateTree(standardId, request.getCategories(), now);

        standard.setUpdateTime(now);
        standardMapper.updateById(standard);
        if (tree != null) {
            writeCategories(standardId, tree.categories());
            tree.removedIndicatorIds().forEach(indicatorMapper::deleteById);
            tree.removedCategoryIds().forEach(categoryMapper::deleteById);
        }

        invalidateCachesAfterCommit(standardId);
        log.info("编辑打分标准成功: standardId={}, operatorId={}", standardId, currentUserId);
        return ResponseVO.success("编辑成功", null);
    }

    @Override
    public ResponseVO<ScoringStandardOverviewVO> getStandardOverview(Long currentUserId) {
        try {
            if (currentUserId == null) {
                return ResponseVO.unauthorized("Token无效，请重新登录");
            }

            User currentUser = userMapper.selectById(currentUserId);
            if (currentUser == null) {
                return ResponseVO.unauthorized("用户不存在");
            }
            if (!isAdmin(currentUser)) {
                return ResponseVO.forbidden("权限不足，只有管理员可以查看打分标准概览");
            }

            Object cache = overviewCacheUtil.getStandardOverviewCache();
            if (cache != null) {
                ScoringStandardOverviewVO cachedOverview = (ScoringStandardOverviewVO) cache;
                log.info("【缓存命中】查询打分标准概览: totalStandards={}", cachedOverview.getTotalStandards());
                return ResponseVO.success("查询成功", cachedOverview);
            }

            ScoringStandardOverviewVO overviewVO = loadStandardOverview();
            overviewCacheUtil.cacheStandardOverview(overviewVO);

            return ResponseVO.success("查询成功", overviewVO);

        } catch (Exception e) {
            log.error("查询打分标准概览异常", e);
            return ResponseVO.error("查询失败: " + e.getMessage());
        }
    }

    public void warmupStandardOverviewCache() {
        try {
            if (overviewCacheUtil.getStandardOverviewCache() != null) {
                return;
            }

            ScoringStandardOverviewVO overviewVO = loadStandardOverview();
            overviewCacheUtil.cacheStandardOverview(overviewVO);

            log.info("全局概览预热完成: key={}, totalStandards={}",
                    RedisKeyUtil.STANDARD_OVERVIEW_KEY, overviewVO.getTotalStandards());
        } catch (Exception e) {
            log.error("全局概览预热异常: key={}", RedisKeyUtil.STANDARD_OVERVIEW_KEY, e);
        }
    }

    private ScoringStandardOverviewVO loadStandardOverview() {
        Map<String, Object> overviewMap = standardMapper.selectStandardOverview();
        if (overviewMap == null) {
            overviewMap = new HashMap<>();
        }

        return new ScoringStandardOverviewVO()
                .setTotalStandards(toLong(overviewMap.get("totalStandards")))
                .setEnabledStandards(toLong(overviewMap.get("enabledStandards")));
    }

    private List<ScoringStandardCreateDTO.CategoryDTO> buildCreateCategories(ScoringStandardCreateDTO request) {
        if (request.getCategories() != null && !request.getCategories().isEmpty()) {
            return request.getCategories();
        }
        if (request.getIndicators() == null || request.getIndicators().isEmpty()) {
            return List.of();
        }
        return List.of(new ScoringStandardCreateDTO.CategoryDTO()
                .setName("默认分类")
                .setIndicators(request.getIndicators()));
    }

    private List<CategoryWithIndicators> prepareCreateTree(
            List<ScoringStandardCreateDTO.CategoryDTO> requestCategories, LocalDateTime now) {
        if (requestCategories.isEmpty()) {
            throw BusinessException.badRequest("分类与指标不能为空");
        }
        List<CategoryWithIndicators> categories = new ArrayList<>();
        int indicatorSort = 0;
        for (ScoringStandardCreateDTO.CategoryDTO dto : requestCategories) {
            String name = requireName(dto == null ? null : dto.getName(), "分类名称");
            if (dto.getIndicators() == null || dto.getIndicators().isEmpty()) {
                throw BusinessException.badRequest("每个分类至少需要包含一个指标");
            }
            var category = new ScoringIndicatorCategory().setCreateTime(now);
            setCategoryFields(category, name, dto.getDescription(), categories.size(), now);
            List<ScoringIndicator> indicators = new ArrayList<>();
            for (ScoringStandardCreateDTO.IndicatorDTO indicatorDTO : dto.getIndicators()) {
                String indicatorName = requireName(indicatorDTO == null ? null : indicatorDTO.getName(), "指标名称");
                var indicator = new ScoringIndicator().setCreateTime(now);
                setIndicatorFields(indicator, indicatorName, indicatorDTO.getDescription(), indicatorDTO.getMinScore(),
                        indicatorDTO.getMaxScore(), indicatorDTO.getRubricLevels(), indicatorSort++);
                indicators.add(indicator);
            }
            categories.add(new CategoryWithIndicators(category, indicators));
        }
        return categories;
    }

    private UpdateTree prepareUpdateTree(Long standardId, List<ScoringStandardUpdateDTO.CategoryDTO> requestCategories,
                                         LocalDateTime now) {
        Map<Long, ScoringIndicatorCategory> remainingCategories = categoryMapper.selectByStandardIdForUpdate(standardId)
                .stream().collect(Collectors.toMap(ScoringIndicatorCategory::getId, item -> item));
        Map<Long, ScoringIndicator> remainingIndicators = indicatorMapper.selectByStandardIdForUpdate(standardId)
                .stream().collect(Collectors.toMap(ScoringIndicator::getId, item -> item));

        List<CategoryWithIndicators> categories = new ArrayList<>();
        int indicatorSort = 0;
        for (ScoringStandardUpdateDTO.CategoryDTO dto : requestCategories) {
            String name = requireName(dto == null ? null : dto.getName(), "分类名称");
            Long categoryId = dto.getId();
            ScoringIndicatorCategory category;
            if (categoryId == null || categoryId <= 0) {
                category = new ScoringIndicatorCategory().setCreateTime(now);
            } else {
                category = remainingCategories.remove(categoryId);
                if (category == null) {
                    throw BusinessException.badRequest("分类ID " + categoryId + " 不属于当前打分标准或重复");
                }
            }
            setCategoryFields(category, name, dto.getDescription(), categories.size(), now);
            List<ScoringIndicator> indicators = new ArrayList<>();
            if (dto.getIndicators() != null) {
                for (ScoringStandardUpdateDTO.IndicatorDTO indicatorDTO : dto.getIndicators()) {
                    indicators.add(prepareUpdatedIndicator(category.getId(), indicatorDTO, remainingIndicators,
                            now, indicatorSort++));
                }
            }
            categories.add(new CategoryWithIndicators(category, indicators));
        }
        return new UpdateTree(categories, remainingCategories.keySet(), remainingIndicators.keySet());
    }

    private ScoringIndicator prepareUpdatedIndicator(Long categoryId, ScoringStandardUpdateDTO.IndicatorDTO dto,
                                                      Map<Long, ScoringIndicator> remainingIndicators,
                                                      LocalDateTime now, int sort) {
        String name = requireName(dto == null ? null : dto.getName(), "指标名称");
        Long id = dto.getId();
        ScoringIndicator indicator;
        if (id == null || id <= 0) {
            indicator = new ScoringIndicator().setCreateTime(now);
        } else {
            indicator = remainingIndicators.remove(id);
            if (indicator == null) {
                throw BusinessException.badRequest("指标ID " + id + " 不属于当前打分标准或重复");
            }
            if (indicator.getCategoryId() != null && !Objects.equals(indicator.getCategoryId(), categoryId)) {
                throw BusinessException.badRequest("指标ID " + id + " 不属于当前分类");
            }
        }

        boolean keepRubric = dto.getRubricLevels() == null;
        List<RubricLevel> levels = keepRubric ? indicator.getRubricLevels() : dto.getRubricLevels();
        try {
            setIndicatorFields(indicator, name, dto.getDescription(), dto.getMinScore(), dto.getMaxScore(), levels, sort);
        } catch (BusinessException exception) {
            if (keepRubric && levels != null && !levels.isEmpty()) {
                throw BusinessException.badRequest(exception.getMessage() + "，请替换或清空原分档");
            }
            throw exception;
        }
        return indicator;
    }

    private void setCategoryFields(ScoringIndicatorCategory category, String name, String description, int sort,
                                   LocalDateTime now) {
        category.setName(name)
                .setDescription(normalizeDescription(description))
                .setSort(sort)
                .setUpdateTime(now);
    }

    private void setIndicatorFields(ScoringIndicator indicator, String name, String description,
                                    Integer minScore, Integer maxScore, List<RubricLevel> levels, int sort) {
        if (minScore == null || maxScore == null || minScore > maxScore) {
            throw BusinessException.badRequest("指标“" + name + "”的分值范围无效");
        }
        try {
            RubricLevels.validate(levels, minScore, maxScore);
        } catch (IllegalArgumentException exception) {
            throw BusinessException.badRequest("指标“" + name + "”的" + exception.getMessage());
        }
        List<RubricLevel> normalizedLevels = null;
        if (levels != null && !levels.isEmpty()) {
            normalizedLevels = levels.stream()
                    .map(level -> new RubricLevel(level.getLabel().strip(), level.getMinScore(),
                            level.getMaxScore(), level.getDescription().strip()))
                    .collect(Collectors.toList());
        }
        indicator.setName(name)
                .setDescription(normalizeDescription(description))
                .setMinScore(minScore)
                .setMaxScore(maxScore)
                .setRubricLevels(normalizedLevels)
                .setSort(sort);
    }

    private void writeCategories(Long standardId, List<CategoryWithIndicators> categories) {
        for (CategoryWithIndicators item : categories) {
            ScoringIndicatorCategory category = item.category();
            if (category.getId() == null) {
                category.setStandardId(standardId);
                categoryMapper.insert(category);
            } else {
                categoryMapper.updateById(category);
            }
            for (ScoringIndicator indicator : item.indicators()) {
                indicator.setCategoryId(category.getId());
                if (indicator.getId() == null) {
                    indicator.setStandardId(standardId);
                    indicatorMapper.insert(indicator);
                } else {
                    indicatorMapper.updateById(indicator);
                }
            }
        }
    }

    private void invalidateCachesAfterCommit(Long standardId) {
        Runnable invalidate = () -> {
            standardCacheUtil.clearStandardCache();
            standardCacheUtil.clearStandardDetailCache(standardId);
            overviewCacheUtil.clearStandardOverviewCache();
        };
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    invalidate.run();
                }
            });
        } else {
            invalidate.run();
        }
    }

    private String requireName(String name, String field) {
        if (name == null || name.trim().isEmpty()) {
            throw BusinessException.badRequest(field + "不能为空");
        }
        return name.trim();
    }

    private LocalDateTime currentTime() {
        return LocalDateTime.now(ZoneId.of(appTimeZone));
    }

    private record CategoryWithIndicators(ScoringIndicatorCategory category, List<ScoringIndicator> indicators) {
    }

    private record UpdateTree(List<CategoryWithIndicators> categories, Set<Long> removedCategoryIds,
                              Set<Long> removedIndicatorIds) {
    }

    private ScoringStandardVO buildStandardVO(ScoringStandard standard,
                                              List<ScoringIndicatorCategory> categories,
                                              List<ScoringIndicator> indicators) {
        ScoringStandardVO vo = new ScoringStandardVO();
        vo.setId(standard.getId());
        vo.setName(standard.getName());
        vo.setCreateTime(standard.getCreateTime());

        List<ScoringStandardVO.IndicatorVO> indicatorVOs = indicators.stream().map(indicator -> {
            ScoringStandardVO.IndicatorVO indicatorVO = new ScoringStandardVO.IndicatorVO();
            indicatorVO.setId(indicator.getId());
            indicatorVO.setCategoryId(indicator.getCategoryId());
            indicatorVO.setName(indicator.getName());
            indicatorVO.setDescription(indicator.getDescription());
            indicatorVO.setMinScore(indicator.getMinScore());
            indicatorVO.setMaxScore(indicator.getMaxScore());
            indicatorVO.setRubricLevels(indicator.getRubricLevels());
            return indicatorVO;
        }).collect(Collectors.toList());
        vo.setIndicators(indicatorVOs);

        Map<Long, List<ScoringStandardVO.IndicatorVO>> indicatorsByCategory = new HashMap<>();
        List<ScoringStandardVO.IndicatorVO> uncategorized = new ArrayList<>();
        for (ScoringStandardVO.IndicatorVO indicatorVO : indicatorVOs) {
            if (indicatorVO.getCategoryId() == null) {
                uncategorized.add(indicatorVO);
            } else {
                indicatorsByCategory.computeIfAbsent(indicatorVO.getCategoryId(), key -> new ArrayList<>())
                        .add(indicatorVO);
            }
        }

        List<ScoringStandardVO.CategoryVO> categoryVOs = new ArrayList<>();
        for (ScoringIndicatorCategory category : categories) {
            ScoringStandardVO.CategoryVO categoryVO = new ScoringStandardVO.CategoryVO();
            categoryVO.setId(category.getId());
            categoryVO.setName(category.getName());
            categoryVO.setDescription(category.getDescription());
            categoryVO.setSort(category.getSort());
            categoryVO.setIndicators(indicatorsByCategory.getOrDefault(category.getId(), new ArrayList<>()));
            categoryVOs.add(categoryVO);
        }

        if (!uncategorized.isEmpty()) {
            ScoringStandardVO.CategoryVO uncategorizedVO = new ScoringStandardVO.CategoryVO();
            uncategorizedVO.setId(null);
            uncategorizedVO.setName("未分类");
            uncategorizedVO.setDescription("");
            uncategorizedVO.setSort(Integer.MAX_VALUE);
            uncategorizedVO.setIndicators(uncategorized);
            categoryVOs.add(uncategorizedVO);
        }

        vo.setCategories(categoryVOs);
        return vo;
    }

    private String normalizeDescription(String description) {
        return description == null ? "" : description.trim();
    }

    private boolean isAdmin(User user) {
        return "super_admin".equals(user.getRole()) || "admin".equals(user.getRole());
    }

    private Long toLong(Object value) {
        if (value == null) {
            return 0L;
        }
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (Exception e) {
            log.warn("统计字段转换失败: {}", value, e);
            return 0L;
        }
    }

    public void warmupStandardListCache() {
        try {
            if (standardCacheUtil.getStandardListCache() != null) {
                return;
            }

            List<ScoringStandard> standards = standardMapper.selectAll();
            List<ScoringStandardVO> standardVOs = standards.stream().map(standard -> {
                List<ScoringIndicatorCategory> categories = categoryMapper.selectByStandardId(standard.getId());
                List<ScoringIndicator> indicators = indicatorMapper.selectByStandardId(standard.getId());
                return buildStandardVO(standard, categories, indicators);
            }).collect(Collectors.toList());

            standardCacheUtil.cacheStandardList(standardVOs);
            log.info("全局热键预热完成: key={}, count={}", "scoring:standard:list", standardVOs.size());
        } catch (Exception e) {
            log.error("全局热键预热异常: scoring:standard:list", e);
        }
    }
}
