package com.eval.gameeval.service.impl;

import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.mapper.*;
import com.eval.gameeval.models.DTO.Project.ClassroomProjectRequest;
import com.eval.gameeval.models.DTO.Project.PeerRosterRequest.PeerRosterAssignment;
import com.eval.gameeval.models.DTO.Project.ProjectCreateDTO;
import com.eval.gameeval.models.DTO.Project.ProjectQueryDTO;
import com.eval.gameeval.models.DTO.Project.ProjectUpdateDTO;
import com.eval.gameeval.models.VO.ProjectCreateVO;
import com.eval.gameeval.models.VO.ProjectOverviewVO;
import com.eval.gameeval.models.VO.ProjectPageVO;
import com.eval.gameeval.models.VO.ProjectVO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.entity.*;
import com.eval.gameeval.service.ClassroomService;
import com.eval.gameeval.service.IProjectService;
import com.eval.gameeval.service.ScoringClock;
import com.eval.gameeval.util.OverviewCacheUtil;
import com.eval.gameeval.util.ProjectCacheUtil;
import com.eval.gameeval.util.RedisKeyUtil;
import com.eval.gameeval.util.ScoringOverviewCacheUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;


import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;


@Slf4j
@Service
public class ProjectServiceImpl implements IProjectService {
    private static final String MALICIOUS_RULE_AUTO = "AUTO";
    private static final String MALICIOUS_RULE_THRESHOLD = "THRESHOLD";
    private static final String DEFAULT_SUBMISSION_FILE_TYPES = "zip,rar,7z";
    private static final String DEFAULT_SUBMISSION_PPT_TYPES = "ppt,pptx,pdf";
    private static final Long DEFAULT_SUBMISSION_MAX_SIZE = 524288000L;
    private static final Long DEFAULT_SUBMISSION_PPT_MAX_SIZE = 104857600L;

    @Resource
    private ScoringClock scoringClock;

    @Resource
    private ProjectMapper projectMapper;

    @Resource
    private ClassroomService classroomService;

    @Resource
    private ClassroomPublicationMapper classroomPublicationMapper;

    @Resource
    private ObjectMapper objectMapper;

    @Resource
    private ProjectGroupMapper groupMapper;

    @Resource
    private ProjectGroupInfoMapper groupInfoMapper;

    @Resource
    private ProjectScorerMapper scorerMapper;

    @Resource
    private PeerScoringMapper peerScoringMapper;

    @Resource
    private ScoringStandardMapper standardMapper;

    @Resource
    private ScoringRecordMapper recordMapper;

    @Resource
    private UserMapper userMapper;

    @Resource
    private ReviewerGroupMemberMapper reviewerGroupMemberMapper;

    @Resource
    private ReviewerGroupMapper reviewerGroupMapper;

    @Resource
    private ProjectCacheUtil projectCacheUtil;

    @Resource
    private ScoringOverviewCacheUtil scoringOverviewCacheUtil;

    @Resource
    private OverviewCacheUtil overviewCacheUtil;

    @Resource
    private ProjectMaliciousRebuildTaskService projectMaliciousRebuildTaskService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ResponseVO<ProjectCreateVO> createProject(Long currentUserId, ProjectCreateDTO request) {
        try {
            // 1. 验证登录态
            if (currentUserId == null) {
                return ResponseVO.unauthorized("Token无效");
            }

            User currentUser = userMapper.selectById(currentUserId);
            if (currentUser == null || (!"super_admin".equals(currentUser.getRole()) && !"admin".equals(currentUser.getRole()))) {
                return ResponseVO.forbidden("权限不足");
            }

            Project project = buildProject(currentUserId, request);

            // 4. 解析小组来源（仅支持 groupIds）
            List<Long> resolvedGroupInfoIds = new ArrayList<>();
            List<Long> distinctGroupIds = request.getGroupIds().stream().distinct().collect(Collectors.toList());
            Map<Long, ProjectGroupInfo> groupInfoMap = loadGroupInfoMapByIds(distinctGroupIds);
            for (Long groupInfoId : distinctGroupIds) {
                if (groupInfoId == null || groupInfoId <= 0) {
                    return ResponseVO.badRequest("小组ID必须大于0");
                }
                if (!groupInfoMap.containsKey(groupInfoId) || classroomPublicationMapper.isClassroomTeam(groupInfoId)) {
                    return ResponseVO.badRequest("小组ID " + groupInfoId + " 不存在");
                }
                resolvedGroupInfoIds.add(groupInfoId);
            }

            // 5. 通过评审组解析打分用户
            ReviewerGroup reviewerGroup = reviewerGroupMapper.selectById(request.getReviewerGroupId());
            if (reviewerGroup == null) {
                return ResponseVO.badRequest("评审组不存在");
            }
            List<Long> resolvedScorerIds = reviewerGroupMemberMapper.selectUserIdsByGroupId(request.getReviewerGroupId());
            if (resolvedScorerIds == null || resolvedScorerIds.isEmpty()) {
                return ResponseVO.badRequest("评审组没有成员");
            }
            resolvedScorerIds = resolvedScorerIds.stream().distinct().collect(Collectors.toList());

            // 5.1 预先校验打分用户，避免项目创建后再失败
            List<Long> validatedScorerIds = new ArrayList<>();
            for (Long scorerId : resolvedScorerIds) {
                if (scorerId == null || scorerId <= 0) {
                    return ResponseVO.badRequest("打分用户ID必须大于0");
                }
                User scorer = userMapper.selectById(scorerId);
                if (scorer == null) {
                    return ResponseVO.badRequest("打分用户ID " + scorerId + " 不存在");
                }
                if (!"scorer".equals(scorer.getRole()) && !"admin".equals(scorer.getRole()) && !"super_admin".equals(scorer.getRole())) {
                    return ResponseVO.badRequest("用户 " + scorerId + " 不是打分用户");
                }
                validatedScorerIds.add(scorerId);
            }

            saveProject(project, resolvedGroupInfoIds, validatedScorerIds);
            invalidateProjectCreation(project.getId(), validatedScorerIds);

            // 10. 构建响应
            ProjectCreateVO responseVO = new ProjectCreateVO();
            BeanUtils.copyProperties(project, responseVO);
            responseVO.setGroupIds(resolvedGroupInfoIds);
            responseVO.setScorerIds(validatedScorerIds);
            responseVO.setReviewerGroupId(request.getReviewerGroupId());


            log.info("创建项目成功: projectId={}, creatorId={}", project.getId(), currentUserId);

            return ResponseVO.success("创建成功", responseVO);

        } catch (Exception e) {
            if (e instanceof BusinessException businessError) {
                return ResponseVO.badRequest(businessError.getMessage());
            }
            log.error("创建项目异常", e);
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseVO.error("创建失败: " + e.getMessage());
        }

    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ResponseVO<ProjectCreateVO> createClassroomProject(Long currentUserId, ClassroomProjectRequest request) {
        User teacher = currentUserId == null ? null : userMapper.selectById(currentUserId);
        if (teacher == null || !Boolean.TRUE.equals(teacher.getIsEnabled())
                || !("admin".equals(teacher.getRole()) || "super_admin".equals(teacher.getRole()))) {
            throw BusinessException.forbidden("仅管理员可以发布课堂项目");
        }

        String publicationKey = request.publicationKey();
        classroomPublicationMapper.reservePublication(currentUserId, publicationKey);
        // 锁定读取得竞争请求实际提交的结果，即使当前事务已建立了较早的读快照。
        String previousResponse = classroomPublicationMapper.selectPublicationResponseForUpdate(currentUserId, publicationKey);
        if (previousResponse != null) {
            return ResponseVO.success("此发布编号已使用，返回首次发布结果", readClassroomPublicationResponse(previousResponse));
        }

        Project project = buildProject(currentUserId, request.project().toProjectSettings());
        boolean peer = request.scoringMode().includesPeerScoring();
        if (request.scoringMode() == ClassroomProjectRequest.Mode.BOTH
                && !Boolean.TRUE.equals(project.getAllowSubmission())) {
            throw BusinessException.badRequest("互评与教师作业终评并用时需开启作业提交");
        }
        if (peer && request.teams().size() < 2) {
            throw BusinessException.badRequest("互评至少需要两个作品组");
        }

        Set<Long> students = classroomService.resolvePublicationStudentIds(currentUserId,
                request.classroomIds().stream().map(Long::valueOf).toList());
        if (students.isEmpty() || students.size() > 1000) {
            throw BusinessException.badRequest("请选择包含 1 至 1000 名有效学生的班级");
        }

        Set<Long> assigned = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (var team : request.teams()) {
            if (!names.add(team.name().strip())) {
                throw BusinessException.badRequest("作品组名称重复");
            }
            for (String memberId : team.memberIds()) {
                Long id = Long.valueOf(memberId);
                if (!students.contains(id) || !assigned.add(id)) {
                    throw BusinessException.badRequest("分组中有重复或不属于所选班级的学生");
                }
            }
        }
        if (!assigned.equals(students)) {
            throw BusinessException.badRequest("请将每名所选班级学生分配到一个作品组");
        }

        Set<Long> guests = new LinkedHashSet<>();
        if (request.guestUsernames() != null) {
            for (String username : request.guestUsernames()) {
                User guest = userMapper.selectByUsername(username);
                if (guest == null || !username.equals(guest.getUsername()) || !Boolean.TRUE.equals(guest.getIsEnabled())
                        || currentUserId.equals(guest.getId()) || students.contains(guest.getId()) || !guests.add(guest.getId())) {
                    throw BusinessException.badRequest("嘉宾账号无效、不可用、已在课堂名单中或重复");
                }
            }
        }

        List<Long> groupIds = new ArrayList<>();
        List<PeerRosterAssignment> peerMembers = new ArrayList<>();
        for (var team : request.teams()) {
            LocalDateTime now = scoringClock.now().toLocalDateTime();
            ProjectGroupInfo group = new ProjectGroupInfo().setName(team.name().strip()).setDescription("")
                    .setIsEnabled(1).setCreateTime(now).setUpdateTime(now);
            groupInfoMapper.insert(group);
            groupIds.add(group.getId());
            if (peer) {
                for (String member : team.memberIds()) {
                    peerMembers.add(new PeerRosterAssignment(member, group.getId().toString(), false));
                }
            }
        }

        List<Long> scorers = new ArrayList<>();
        if (peer) {
            peerMembers.forEach(member -> scorers.add(Long.valueOf(member.userId())));
            guests.forEach(id -> peerMembers.add(new PeerRosterAssignment(id.toString(), null, true)));
        } else {
            scorers.add(currentUserId);
        }
        scorers.addAll(guests);
        saveProject(project, groupIds, scorers);
        classroomPublicationMapper.insertPublication(project.getId(), request.scoringMode().name());
        for (int i = 0; i < request.teams().size(); i++) {
            classroomPublicationMapper.insertStudents(project.getId(), groupIds.get(i),
                    request.teams().get(i).memberIds().stream().map(Long::valueOf).toList());
        }

        if (peer) {
            peerScoringMapper.advanceRevision(project.getId());
            peerScoringMapper.insertMembers(project.getId(), peerMembers);
        }

        ProjectCreateVO result = new ProjectCreateVO();
        BeanUtils.copyProperties(project, result);
        result.setGroupIds(groupIds).setScorerIds(scorers);
        classroomPublicationMapper.completePublication(currentUserId, publicationKey, project.getId(),
                writeClassroomPublicationResponse(result));
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                invalidateProjectCreation(project.getId(), scorers);
            }
        });
        return ResponseVO.success("课堂项目已发布", result);
    }

    private ProjectCreateVO readClassroomPublicationResponse(String response) {
        try {
            return objectMapper.readValue(response, ProjectCreateVO.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法读取课堂项目的首次发布结果", e);
        }
    }

    private String writeClassroomPublicationResponse(ProjectCreateVO result) {
        try {
            return objectMapper.writeValueAsString(result);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法保存课堂项目的首次发布结果", e);
        }
    }

    private Project buildProject(Long currentUserId, ProjectCreateDTO request) {
        // 2. 验证打分标准是否存在
        ScoringStandard standard = standardMapper.selectById(request.getStandardId());
        if (standard == null) {
            throw BusinessException.badRequest("打分标准不存在");
        }

        // 3. 验证日期
        if (request.getStartDate().isAfter(request.getEndDate())) {
            throw BusinessException.badRequest("起始日期不能晚于结束日期");
        }

        String maliciousRuleType = normalizeMaliciousRuleType(request.getMaliciousRuleType());
        if (maliciousRuleType == null) {
            throw BusinessException.badRequest("恶意判定规则类型不正确，仅支持 AUTO 或 THRESHOLD");
        }
        BigDecimal maliciousScoreLower = request.getMaliciousScoreLower();
        BigDecimal maliciousScoreUpper = request.getMaliciousScoreUpper();
        if (MALICIOUS_RULE_THRESHOLD.equals(maliciousRuleType)) {
            if (maliciousScoreLower == null || maliciousScoreUpper == null) {
                throw BusinessException.badRequest("阈值模式下必须同时设置最低分和最高分");
            }
            if (maliciousScoreLower.compareTo(maliciousScoreUpper) > 0) {
                throw BusinessException.badRequest("最低分阈值不能大于最高分阈值");
            }
        } else {
            maliciousScoreLower = null;
            maliciousScoreUpper = null;
        }

        // 6. 创建项目
        Project project = new Project();
        project.setName(request.getName());
        project.setDescription(request.getDescription() != null ? request.getDescription() : "");

        LocalDateTime startDateTime = request.getStartDate();
        LocalDateTime endDateTime = request.getEndDate();
        project.setStartDate(startDateTime);
        project.setEndDate(endDateTime);

        LocalDateTime now = scoringClock.now().toLocalDateTime();
        String status;
        if (now.isBefore(startDateTime)) {
            status = "not_started";      // 未开始
        } else if (ScoringClock.pastDeadline(now, endDateTime)) {
            status = "ended";            // 已结束
        } else {
            status = "ongoing";      // 进行中
        }
        project.setStatus(status);
        project.setIsEnabled(request.getIsEnabled() != null ? request.getIsEnabled() : true);
        project.setStandardId(request.getStandardId());
        project.setMaliciousRuleType(maliciousRuleType);
        project.setMaliciousScoreLower(maliciousScoreLower);
        project.setMaliciousScoreUpper(maliciousScoreUpper);
        project.setCreatorId(currentUserId);
        project.setCreateTime(now);
        project.setUpdateTime(now);

        String submissionConfigError = applySubmissionConfig(project, request);
        if (submissionConfigError != null) {
            throw BusinessException.badRequest(submissionConfigError);
        }
        return project;
    }

    private void saveProject(Project project, List<Long> resolvedGroupInfoIds, List<Long> validatedScorerIds) {
        projectMapper.insert(project);
        LocalDateTime now = scoringClock.now().toLocalDateTime();
        // 7. 创建小组关联
        List<ProjectGroup> groups = new ArrayList<>();
        for (Long groupInfoId : resolvedGroupInfoIds) {
            ProjectGroup group = new ProjectGroup();
            group.setProjectId(project.getId());
            group.setGroupInfoId(groupInfoId);
            group.setCreateTime(now);
            group.setUpdateTime(now);
            groups.add(group);
        }
        if (!groups.isEmpty()) {
            groupMapper.insertBatch(groups);
        }

        // 8. 创建打分用户关联
        List<ProjectScorer> scorers = new ArrayList<>();
        for (Long scorerId : validatedScorerIds) {
            ProjectScorer scorerRel = new ProjectScorer();
            scorerRel.setProjectId(project.getId());
            scorerRel.setUserId(scorerId);
            scorerRel.setCreateTime(now);
            scorers.add(scorerRel);
        }
        if (!scorers.isEmpty()) {
            scorerMapper.insertBatch(scorers);
        }
    }

    private void invalidateProjectCreation(Long projectId, List<Long> validatedScorerIds) {
        // 9. 清除缓存
        projectCacheUtil.clearAllProjectListCache(); // 清除全局项目列表缓存
        projectCacheUtil.clearPlatformStatisticsCache(); // 清除平台统计缓存
        projectCacheUtil.clearProjectStatisticsCache(projectId);
        overviewCacheUtil.clearProjectOverviewCache();
        overviewCacheUtil.clearStandardOverviewCache();
        overviewCacheUtil.clearGroupOverviewCache();

        // 清除所有打分用户的授权项目缓存，确保他们能立即看到新项目
        clearUserProjectCaches(validatedScorerIds, projectId, "createProject");
        log.info("创建项目成功并触发缓存清除: projectId={}", projectId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ResponseVO<Void> updateProject(Long currentUserId, Long projectId, ProjectUpdateDTO request) {
        try {
            // 1. 验证登录态
            if (currentUserId == null) {
                return ResponseVO.unauthorized("Token无效");
            }

            projectMapper.lockProjectByIdForUpdate(projectId);
            User currentUser = userMapper.selectById(currentUserId);
            if (currentUser == null || (!"super_admin".equals(currentUser.getRole()) && !"admin".equals(currentUser.getRole()))) {
                return ResponseVO.forbidden("权限不足");
            }

            // 2. 查询项目
            Project project = projectMapper.selectById(projectId);
            if (project == null) {
                return ResponseVO.notFound("项目不存在");
            }

            List<Long> oldScorerIds = scorerMapper.selectByProjectId(projectId).stream()
                    .map(ProjectScorer::getUserId)
                    .collect(Collectors.toList());

            boolean peer = peerScoringMapper.selectRevision(projectId) != null;
            List<Long> addedGroups = List.of();
            List<Long> removedGroups = List.of();
            if (request.getGroupIds() != null) {
                List<Long> requested = request.getGroupIds();
                Set<Long> requestedIds = new HashSet<>(requested);
                if (requestedIds.contains(null) || requestedIds.size() != requested.size()
                        || loadGroupInfoMapByIds(requested).size() != requested.size()) {
                    return ResponseVO.badRequest("小组不存在或重复");
                }
                Set<Long> current = new HashSet<>(groupMapper.lockGroupIdsForUpdate(projectId));
                addedGroups = requested.stream().filter(id -> !current.contains(id)).toList();
                removedGroups = current.stream().filter(id -> !requestedIds.contains(id)).toList();
            }
            var classroom = classroomPublicationMapper.selectAccess(projectId);
            if (classroom != null && !classroom.canManage(currentUserId, currentUser.getRole())) {
                return ResponseVO.forbidden("无权管理该课堂项目");
            }
            if (classroom != null && (!addedGroups.isEmpty() || !removedGroups.isEmpty()
                    || differentMembers(request.getScorerIds(), oldScorerIds))) {
                return ResponseVO.badRequest("课堂项目发布后保留作品组和评分名单");
            }
            if (classroom != null && "BOTH".equals(classroom.scoringMode()) && Boolean.FALSE.equals(request.getAllowSubmission())) {
                return ResponseVO.badRequest("互评与教师作业终评并用时需开启作业提交");
            }
            if (addedGroups.stream().anyMatch(classroomPublicationMapper::isClassroomTeam)) {
                return ResponseVO.badRequest("课堂作品组只能用于原项目");
            }
            if (peer && (!addedGroups.isEmpty() || !removedGroups.isEmpty()
                    || differentMembers(request.getScorerIds(), oldScorerIds))) {
                return ResponseVO.badRequest("互评项目不能直接增删小组或评分人");
            }
            if (!removedGroups.isEmpty() && groupMapper.selectScoredGroup(projectId, removedGroups) != null) {
                return ResponseVO.badRequest("不能移除已有评分的小组");
            }

            // 3. 构建更新对象（保留原值）
            Project updateProject = new Project();
            updateProject.setId(projectId);
            updateProject.setUpdateTime(LocalDateTime.now());

            updateProject.setName(request.getName() != null ? request.getName() : project.getName());
            updateProject.setDescription(request.getDescription() != null ? request.getDescription() : project.getDescription());
            LocalDateTime effectiveStartDate = request.getStartDate() != null ? request.getStartDate() : project.getStartDate();
            LocalDateTime effectiveEndDate = request.getEndDate() != null ? request.getEndDate() : project.getEndDate();
            if (effectiveStartDate.isAfter(effectiveEndDate)) {
                return ResponseVO.badRequest("起始日期不能晚于结束日期");
            }
            updateProject.setStartDate(effectiveStartDate);
            updateProject.setEndDate(effectiveEndDate);
            updateProject.setIsEnabled(request.getIsEnabled() != null ? request.getIsEnabled() : project.getIsEnabled());
            updateProject.setStandardId(request.getStandardId() != null ? request.getStandardId() : project.getStandardId());
            String effectiveRuleType = normalizeMaliciousRuleType(
                    request.getMaliciousRuleType() != null ? request.getMaliciousRuleType() : project.getMaliciousRuleType()
            );
            if (effectiveRuleType == null) {
                return ResponseVO.badRequest("恶意判定规则类型不正确，仅支持 AUTO 或 THRESHOLD");
            }
            BigDecimal effectiveScoreLower = request.getMaliciousScoreLower() != null
                    ? request.getMaliciousScoreLower()
                    : project.getMaliciousScoreLower();
            BigDecimal effectiveScoreUpper = request.getMaliciousScoreUpper() != null
                    ? request.getMaliciousScoreUpper()
                    : project.getMaliciousScoreUpper();
            if (MALICIOUS_RULE_THRESHOLD.equals(effectiveRuleType)) {
                if (effectiveScoreLower == null || effectiveScoreUpper == null) {
                    return ResponseVO.badRequest("阈值模式下必须同时设置最低分和最高分");
                }
                if (effectiveScoreLower.compareTo(effectiveScoreUpper) > 0) {
                    return ResponseVO.badRequest("最低分阈值不能大于最高分阈值");
                }
            } else {
                effectiveScoreLower = null;
                effectiveScoreUpper = null;
            }
            updateProject.setMaliciousRuleType(effectiveRuleType);
            updateProject.setMaliciousScoreLower(effectiveScoreLower);
            updateProject.setMaliciousScoreUpper(effectiveScoreUpper);

            String submissionConfigError = applySubmissionConfig(project, request, updateProject);
            if (submissionConfigError != null) {
                return ResponseVO.badRequest(submissionConfigError);
            }
            // 根据当前时间与项目时间范围的关系设置状态

            LocalDateTime now = scoringClock.now().toLocalDateTime();
            LocalDateTime startDateTime = effectiveStartDate;
            LocalDateTime endDateTime = effectiveEndDate;
            String status;
            if (now.isBefore(startDateTime)) {
                status = "not_started";      // 未开始
            } else if (ScoringClock.pastDeadline(now, endDateTime)) {
                status = "ended";            // 已结束
            } else {
                status = "ongoing";      // 进行中
            }
            updateProject.setStatus(status); // 状态

            // 4. 更新项目
            projectMapper.updateById(updateProject);

            // 5. 只移除已确认无评分的关联，保留其余关联及评分主记录和明细。
            if (!removedGroups.isEmpty()) {
                groupMapper.deleteGroups(projectId, removedGroups);
            }
            if (!addedGroups.isEmpty()) {
                groupMapper.insertBatch(addedGroups.stream()
                        .map(id -> new ProjectGroup().setProjectId(projectId).setGroupInfoId(id)
                                .setCreateTime(now).setUpdateTime(now))
                        .toList());
            }

            if (!peer && request.getScorerIds() != null) {
                scorerMapper.deleteByProjectId(projectId);
                List<ProjectScorer> scorers = new ArrayList<>();
                for (Long scorerId : request.getScorerIds()) {
                    ProjectScorer scorer = new ProjectScorer();
                    scorer.setProjectId(projectId);
                    scorer.setUserId(scorerId);
                    scorer.setCreateTime(LocalDateTime.now());
                    scorers.add(scorer);
                }
                if (!scorers.isEmpty()) {
                    scorerMapper.insertBatch(scorers);
                }
            }

            if (!Objects.equals(project.getMaliciousRuleType(), effectiveRuleType)
                    || !Objects.equals(project.getMaliciousScoreLower(), effectiveScoreLower)
                    || !Objects.equals(project.getMaliciousScoreUpper(), effectiveScoreUpper)) {
                triggerProjectMaliciousRebuildAfterCommit(projectId, effectiveRuleType, effectiveScoreLower, effectiveScoreUpper);
            }

            List<Long> currentScorerIds = scorerMapper.selectByProjectId(projectId).stream()
                    .map(ProjectScorer::getUserId)
                    .toList();
            List<Long> affectedScorerIds = mergeDistinctUserIds(oldScorerIds, currentScorerIds);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    projectCacheUtil.clearProjectDetailCache(projectId);
                    projectCacheUtil.clearAllProjectListCache();
                    projectCacheUtil.clearProjectGroupsCache(projectId);
                    projectCacheUtil.clearPlatformStatisticsCache();
                    projectCacheUtil.clearProjectStatisticsCache(projectId);
                    overviewCacheUtil.clearProjectOverviewCache();
                    overviewCacheUtil.clearStandardOverviewCache();
                    overviewCacheUtil.clearGroupOverviewCache();
                    clearUserProjectCaches(affectedScorerIds, projectId, "updateProject");
                }
            });

            log.info("编辑项目成功: projectId={}, operator={}", projectId, currentUserId);

            return ResponseVO.<Void>success("编辑成功",null);

        } catch (DataAccessException e) {
            // 事务回滚后，由统一异常处理器区分可重试锁冲突和不可重试的数据错误。
            throw e;
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            log.error("编辑项目异常: projectId={}", projectId, e);
            return ResponseVO.error("编辑项目失败");
        }
    }

    private boolean differentMembers(List<Long> requested, List<Long> current) {
        return requested != null && (requested.size() != current.size()
                || !new HashSet<>(requested).equals(new HashSet<>(current)));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ResponseVO<Void> endProject(Long currentUserId, Long projectId) {
        try {
            // 1. 验证登录态
            if (currentUserId == null) {
                return ResponseVO.unauthorized("Token无效");
            }

            User currentUser = userMapper.selectById(currentUserId);
            if (currentUser == null || (!"super_admin".equals(currentUser.getRole()) && !"admin".equals(currentUser.getRole()))) {
                return ResponseVO.forbidden("权限不足");
            }

            // 2. 查询项目
            Project project = projectMapper.selectById(projectId);
            if (project == null) {
                return ResponseVO.notFound("项目不存在");
            }

            // 3. 检查项目状态
            if ("ended".equals(project.getStatus())) {
                return ResponseVO.badRequest("项目已结束");
            }

            // 4. 结束项目
            projectMapper.endProject(projectId, LocalDateTime.now());

            projectCacheUtil.clearProjectDetailCache(projectId);
            projectCacheUtil.clearAllProjectListCache();
            projectCacheUtil.clearPlatformStatisticsCache();
            projectCacheUtil.clearProjectStatisticsCache(projectId);
            overviewCacheUtil.clearProjectOverviewCache();
            
            // 清除所有相关用户的授权项目缓存
            List<ProjectScorer> projectScorers = scorerMapper.selectByProjectId(projectId);
            List<Long> scorerIds = projectScorers.stream().map(ProjectScorer::getUserId).collect(Collectors.toList());
            clearUserProjectCaches(scorerIds, projectId, "endProject");
            
            log.info("结束项目成功: projectId={}, operator={}", projectId, currentUserId);

            return ResponseVO.<Void>success("项目已结束",null);

        } catch (Exception e) {
            log.error("结束项目异常: projectId={}", projectId, e);
            return ResponseVO.error("结束失败: " + e.getMessage());
        }
    }

    @Override
    public ResponseVO<ProjectPageVO> getProjectList(Long currentUserId, ProjectQueryDTO query) {
        try {
            // 1. 验证登录态
            if (currentUserId == null) {
                return ResponseVO.unauthorized("Token无效");
            }
            User manager = userMapper.selectById(currentUserId);
            if (manager == null || !("admin".equals(manager.getRole()) || "super_admin".equals(manager.getRole()))) {
                return ResponseVO.forbidden("权限不足");
            }
            Long classroomOwner = "super_admin".equals(manager.getRole()) ? null : currentUserId;

            // 1.1 兜底纠偏项目状态并触发缓存失效闭环
            reconcileProjectStatuses("getProjectList");

            // 2. 处理分页
            int page = query.getPage() != null ? query.getPage() : 1;
            int size = query.getSize() != null ? query.getSize() : 10;
            int offset = (page - 1) * size;

            // 3. 构建分页缓存键
            String cacheKey = RedisKeyUtil.buildProjectListKey(
                    query.getStatus(),
                    query.getIsEnabled(),
                    query.getKeyWords(),
                    page,
                    size
            ) + (classroomOwner == null ? "" : ":teacher:" + classroomOwner);

            // 4. 尝试从缓存获取
            Object cache = projectCacheUtil.getProjectListCache(cacheKey);
            if (cache != null) {
                @SuppressWarnings("unchecked")
                ProjectPageVO cachedPage = (ProjectPageVO) cache;
                List<Long> staleProjectIds = collectStaleProjectIdsFromPage(cachedPage);
                if (!staleProjectIds.isEmpty()) {
                    invalidateStatusChangeCaches(staleProjectIds, "getProjectList:cacheHitStale");
                } else {
                log.info("【缓存命中】获取项目列表: key={}, total={}", cacheKey, cachedPage.getTotal());
                return ResponseVO.success("查询成功", cachedPage);
                }
            }
            // 5. 查询项目列表
            log.info("【缓存未命中】查询数据库: key={}", cacheKey);
            List<Project> projects = projectMapper.selectPage(offset, size, query.getStatus(), query.getIsEnabled(), query.getKeyWords(), classroomOwner);
            Long total = projectMapper.countTotal(query.getStatus(), query.getIsEnabled(), query.getKeyWords(), classroomOwner);

            // 6. 转换为VO
            List<ProjectVO> projectVOs = new ArrayList<>();
            List<Long> projectIds = projects.stream().map(Project::getId).collect(Collectors.toList());
            Map<Long, List<Long>> groupIdsByProjectId = loadGroupIdsByProjectIds(projectIds);
            Map<Long, List<Long>> scorerIdsByProjectId = loadScorerIdsByProjectIds(projectIds);
            for (Project project : projects) {
                ProjectVO vo = new ProjectVO();
                BeanUtils.copyProperties(project, vo);

                // 查询关联的小组
                vo.setGroupIds(groupIdsByProjectId.getOrDefault(project.getId(), Collections.emptyList()));

                // 查询关联的打分用户
                vo.setScorerIds(scorerIdsByProjectId.getOrDefault(project.getId(), Collections.emptyList()));

                projectVOs.add(vo);
            }

            // 7. 构建分页响应
            ProjectPageVO pageVO = new ProjectPageVO();
            pageVO.setList(projectVOs);
            pageVO.setTotal(total);
            pageVO.setPage(page);
            pageVO.setSize(size);

            projectCacheUtil.cacheProjectList(cacheKey, pageVO);
            log.info("查询项目列表成功: count={}", projectVOs.size());

            return ResponseVO.success("查询成功", pageVO);

        } catch (Exception e) {
            log.error("查询项目列表异常", e);
            return ResponseVO.error("查询失败: " + e.getMessage());
        }
    }

    @Override
    public ResponseVO<ProjectVO> getProjectDetail(Long currentUserId, Long projectId) {
        try {
            // 1. 验证登录态
            if (currentUserId == null) {
                return ResponseVO.unauthorized("Token无效");
            }

            // 1.0 课堂管理视图按项目归属授权，个人视图按评分分配授权。
            User currentUser = userMapper.selectById(currentUserId);
            if (currentUser == null) {
                return ResponseVO.unauthorized("Token无效");
            }
            String role = currentUser.getRole();
            var classroom = classroomPublicationMapper.selectAccess(projectId);
            boolean canManage = classroom == null ? "super_admin".equals(role) || "admin".equals(role)
                    : classroom.canManage(currentUserId, role);
            ScoringScope scope = canManage ? null : projectMapper.selectScoringScope(projectId, currentUserId);
            if (!canManage && (scope == null || !scope.eligible())) {
                return ResponseVO.forbidden("权限不足");
            }
            boolean personalView = !canManage && (classroom != null || scope.peer());

            // 1.1 兜底纠偏项目状态并触发缓存失效闭环
            reconcileProjectStatuses("getProjectDetail");

            // 2. 缓存穿透防护 - 检查空值缓存
            if (projectCacheUtil.isProjectNullCached(projectId)) {
                log.warn("【缓存穿透防护】空值缓存命中: projectId={}", projectId);
                return ResponseVO.notFound("项目不存在");
            }

            // 3. 尝试从缓存获取详情
            Object cache = personalView ? null : projectCacheUtil.getProjectDetailCache(projectId);
            if (cache != null) {
                ProjectVO cachedVO = (ProjectVO) cache;
                if (!isStatusFresh(cachedVO.getStatus(), cachedVO.getStartDate(), cachedVO.getEndDate())) {
                    invalidateStatusChangeCaches(Collections.singletonList(projectId), "getProjectDetail:cacheHitStale");
                } else {
                    log.info("【缓存命中】获取项目详情: projectId={}", projectId);
                    return ResponseVO.success("查询成功", cachedVO);
                }
            }

            // 4. 缓存未命中：查询数据库
            log.info("【缓存未命中】查询数据库: projectId={}", projectId);
            Project project = projectMapper.selectById(projectId);
            if (project == null) {
                projectCacheUtil.cacheProjectNull(projectId);
                log.warn("【缓存穿透防护】写入空值缓存: projectId={}", projectId);
                return ResponseVO.notFound("项目不存在");
            }

            // 5. 构建响应
            ProjectVO responseVO = new ProjectVO();
            BeanUtils.copyProperties(project, responseVO);

            List<Long> groupIds = groupMapper.selectByProjectId(projectId).stream()
                    .map(ProjectGroup::getGroupInfoId).collect(Collectors.toList());
            if (personalView) {
                responseVO.setGroupIds(groupIds.stream().filter(scope::allows).toList());
                responseVO.setScorerIds(Collections.emptyList());
            } else {
                responseVO.setGroupIds(groupIds);
                responseVO.setScorerIds(scorerMapper.selectByProjectId(projectId).stream()
                        .map(ProjectScorer::getUserId).collect(Collectors.toList()));
                projectCacheUtil.cacheProjectDetail(projectId, responseVO);
            }
            log.info("查询项目详情成功: projectId={}", projectId);

            return ResponseVO.success("查询成功", responseVO);

        } catch (Exception e) {
            log.error("查询项目详情异常: projectId={}", projectId, e);
            return ResponseVO.error("查询失败: " + e.getMessage());
        }
    }

    @Override
    public ResponseVO<ProjectPageVO> getAuthorizedProjects(Long currentUserId, ProjectQueryDTO query) {
        try {
            // 1. 验证登录态
            if (currentUserId == null) {
                return ResponseVO.unauthorized("Token无效");
            }

            // 1.1 兜底纠偏项目状态并触发缓存失效闭环
            reconcileProjectStatuses("getAuthorizedProjects");

            ProjectQueryDTO safeQuery = query != null ? query : new ProjectQueryDTO();
            int page = safeQuery.getPage() != null ? safeQuery.getPage() : 1;
            int size = safeQuery.getSize() != null ? safeQuery.getSize() : 10;
            page = Math.max(page, 1);
            size = Math.max(size, 1);
            int offset = (page - 1) * size;

            // 2. 构建缓存键（包含查询条件）
            String cacheKey = RedisKeyUtil.buildAuthorizedProjectsKey(
                    currentUserId,
                    safeQuery.getStatus(),
                    safeQuery.getIsEnabled(),
                    safeQuery.getKeyWords(),
                    page,
                    size
            );

            // 先读当前授权，旧缓存既不能恢复已撤销的项目，也不能覆盖新名单。
            List<ScoringScope> assigned = projectMapper.selectAssignedScopes(currentUserId);
            boolean cacheable = assigned.stream().noneMatch(scope -> scope.peer() || scope.classroom());
            Map<Long, ScoringScope> scopes = assigned.stream().filter(ScoringScope::eligible)
                    .collect(Collectors.toMap(ScoringScope::projectId, scope -> scope));
            Object cache = cacheable ? projectCacheUtil.getAuthorizedProjectsCache(cacheKey) : null;
            if (cache instanceof ProjectPageVO cachedPage
                    && cachedPage.getList().stream().allMatch(row -> scopes.containsKey(row.getId()))) {
                List<Long> staleProjectIds = collectStaleProjectIdsFromPage(cachedPage);
                if (staleProjectIds.isEmpty()) {
                    return ResponseVO.success("查询成功", cachedPage);
                }
                invalidateStatusChangeCaches(staleProjectIds, "getAuthorizedProjects:cacheHitStale");
            }

            List<Long> eligibleIds = new ArrayList<>(scopes.keySet());
            List<Project> projects = eligibleIds.isEmpty() ? Collections.emptyList() : projectMapper.selectPageByProjectIds(
                    eligibleIds, offset, size, safeQuery.getStatus(), safeQuery.getIsEnabled(), safeQuery.getKeyWords());
            Long total = eligibleIds.isEmpty() ? 0L : projectMapper.countByProjectIds(
                    eligibleIds, safeQuery.getStatus(), safeQuery.getIsEnabled(), safeQuery.getKeyWords());

            List<ProjectVO> projectVOs = new ArrayList<>();
            List<Long> projectIds = projects.stream().map(Project::getId).toList();
            Map<Long, List<Long>> groupIdsByProjectId = loadGroupIdsByProjectIds(projectIds);
            Map<Long, List<Long>> scorerIdsByProjectId = loadScorerIdsByProjectIds(
                    projectIds.stream().filter(id -> !scopes.get(id).peer() && !scopes.get(id).classroom()).toList());
            for (Project project : projects) {
                ProjectVO vo = new ProjectVO();
                BeanUtils.copyProperties(project, vo);
                ScoringScope scope = scopes.get(project.getId());
                List<Long> groups = groupIdsByProjectId.getOrDefault(project.getId(), Collections.emptyList());
                vo.setGroupIds(scope.peer() ? groups.stream().filter(scope::allows).toList() : groups);
                vo.setScorerIds(scorerIdsByProjectId.getOrDefault(project.getId(), Collections.emptyList()));
                projectVOs.add(vo);
            }

            ProjectPageVO pageVO = new ProjectPageVO();
            pageVO.setList(projectVOs);
            pageVO.setTotal(total);
            pageVO.setPage(page);
            pageVO.setSize(size);

            if (cacheable) {
                projectCacheUtil.cacheAuthorizedProjects(cacheKey, pageVO);
            }
            log.info("查询授权项目列表成功: userId={}, status={}, isEnabled={}, keyWords={}, page={}, size={}, count={}, total={}",
                    currentUserId, safeQuery.getStatus(), safeQuery.getIsEnabled(), safeQuery.getKeyWords(), page, size, projectVOs.size(), total);

            return ResponseVO.success("查询成功", pageVO);

        } catch (Exception e) {
            log.error("查询授权项目列表异常: userId={}", currentUserId, e);
            return ResponseVO.error("查询失败: " + e.getMessage());
        }
    }

    @Override
    public ResponseVO<ProjectOverviewVO> getProjectOverview(Long currentUserId) {
        try {
            if (currentUserId == null) {
                return ResponseVO.unauthorized("Token无效");
            }

            User currentUser = userMapper.selectById(currentUserId);
            if (currentUser == null || (!"super_admin".equals(currentUser.getRole()) && !"admin".equals(currentUser.getRole()))) {
                return ResponseVO.forbidden("权限不足");
            }

            reconcileProjectStatuses("getProjectOverview");

            Object cache = overviewCacheUtil.getProjectOverviewCache();
            if (cache != null) {
                ProjectOverviewVO cachedOverview = (ProjectOverviewVO) cache;
                log.info("【缓存命中】查询项目概览: totalProjects={}", cachedOverview.getTotalProjects());
                return ResponseVO.success("查询成功", cachedOverview);
            }

            ProjectOverviewVO overviewVO = loadProjectOverview();
            overviewCacheUtil.cacheProjectOverview(overviewVO);

            return ResponseVO.success("查询成功", overviewVO);

        } catch (Exception e) {
            log.error("查询项目概览异常", e);
            return ResponseVO.error("查询失败: " + e.getMessage());
        }
    }

    private void clearUserProjectCaches(List<Long> userIds, Long projectId, String scene) {
        if (userIds == null || userIds.isEmpty()) {
            return;
        }
        Set<Long> distinctUserIds = new HashSet<>(userIds);
        for (Long userId : distinctUserIds) {
            if (userId == null) {
                continue;
            }
            projectCacheUtil.clearAuthorizedProjectsCache(userId);
            scoringOverviewCacheUtil.clearUserOverviewCache(userId);
            log.debug("清除用户项目相关缓存: scene={}, userId={}, projectId={}", scene, userId, projectId);
        }
    }

    private List<Long> mergeDistinctUserIds(List<Long> userIds1, List<Long> userIds2) {
        Set<Long> result = new HashSet<>();
        if (userIds1 != null) {
            result.addAll(userIds1);
        }
        if (userIds2 != null) {
            result.addAll(userIds2);
        }
        return new ArrayList<>(result);
    }

    private Map<Long, ProjectGroupInfo> loadGroupInfoMapByIds(List<Long> groupInfoIds) {
        if (groupInfoIds == null || groupInfoIds.isEmpty()) {
            return Collections.emptyMap();
        }

        List<Long> distinctGroupIds = groupInfoIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
        if (distinctGroupIds.isEmpty()) {
            return Collections.emptyMap();
        }

        List<ProjectGroupInfo> groupInfos = groupInfoMapper.selectByIds(distinctGroupIds);
        if (groupInfos == null || groupInfos.isEmpty()) {
            return Collections.emptyMap();
        }

        Map<Long, ProjectGroupInfo> result = new HashMap<>();
        for (ProjectGroupInfo info : groupInfos) {
            if (info != null && info.getId() != null) {
                result.put(info.getId(), info);
            }
        }
        return result;
    }

    private Map<Long, List<Long>> loadGroupIdsByProjectIds(List<Long> projectIds) {
        if (projectIds == null || projectIds.isEmpty()) {
            return Collections.emptyMap();
        }
        List<Map<String, Object>> rows = groupMapper.selectGroupIdsByProjectIds(projectIds);
        Map<Long, List<Long>> result = new HashMap<>();
        for (Map<String, Object> row : rows) {
            Long projectId = toLong(row.get("projectId"));
            Long groupId = toLong(row.get("groupInfoId"));
            if (projectId == null || groupId == null) {
                continue;
            }
            result.computeIfAbsent(projectId, key -> new ArrayList<>()).add(groupId);
        }
        return result;
    }

    private Map<Long, List<Long>> loadScorerIdsByProjectIds(List<Long> projectIds) {
        if (projectIds == null || projectIds.isEmpty()) {
            return Collections.emptyMap();
        }
        List<Map<String, Object>> rows = scorerMapper.selectUserIdsByProjectIds(projectIds);
        Map<Long, List<Long>> result = new HashMap<>();
        for (Map<String, Object> row : rows) {
            Long projectId = toLong(row.get("projectId"));
            Long userId = toLong(row.get("userId"));
            if (projectId == null || userId == null) {
                continue;
            }
            result.computeIfAbsent(projectId, key -> new ArrayList<>()).add(userId);
        }
        return result;
    }

    public void reconcileProjectStatusesByScheduler() {
        reconcileProjectStatuses("scheduler");
    }

    public void warmupDefaultProjectListCache() {
        try {
            reconcileProjectStatuses("warmupDefaultProjectListCache");

            int page = 1;
            int size = 10;
            int offset = 0;
            String cacheKey = RedisKeyUtil.buildProjectListKey(null, true, null, page, size);
            if (projectCacheUtil.getProjectListCache(cacheKey) != null) {
                return;
            }

            List<Project> projects = projectMapper.selectPage(offset, size, null, true, null, null);
            Long total = projectMapper.countTotal(null, true, null, null);

            List<ProjectVO> projectVOs = new ArrayList<>();
            List<Long> projectIds = projects.stream().map(Project::getId).collect(Collectors.toList());
            Map<Long, List<Long>> groupIdsByProjectId = loadGroupIdsByProjectIds(projectIds);
            Map<Long, List<Long>> scorerIdsByProjectId = loadScorerIdsByProjectIds(projectIds);
            for (Project project : projects) {
                ProjectVO vo = new ProjectVO();
                BeanUtils.copyProperties(project, vo);

                vo.setGroupIds(groupIdsByProjectId.getOrDefault(project.getId(), Collections.emptyList()));

                vo.setScorerIds(scorerIdsByProjectId.getOrDefault(project.getId(), Collections.emptyList()));

                projectVOs.add(vo);
            }

            ProjectPageVO pageVO = new ProjectPageVO();
            pageVO.setList(projectVOs);
            pageVO.setTotal(total);
            pageVO.setPage(page);
            pageVO.setSize(size);

            projectCacheUtil.cacheProjectList(cacheKey, pageVO);
            log.info("全局热键预热完成: key={}, count={}, total={}", cacheKey, projectVOs.size(), total);
        } catch (Exception e) {
            log.error("全局热键预热异常: project:list 默认首页", e);
        }
    }

    public void warmupProjectOverviewCache() {
        try {
            if (overviewCacheUtil.getProjectOverviewCache() != null) {
                return;
            }

            ProjectOverviewVO overviewVO = loadProjectOverview();
            overviewCacheUtil.cacheProjectOverview(overviewVO);

            log.info("全局概览预热完成: key={}, totalProjects={}",
                    RedisKeyUtil.PROJECT_OVERVIEW_KEY, overviewVO.getTotalProjects());
        } catch (Exception e) {
            log.error("全局概览预热异常: key={}", RedisKeyUtil.PROJECT_OVERVIEW_KEY, e);
        }
    }

    private ProjectOverviewVO loadProjectOverview() {
        Map<String, Object> overviewMap = projectMapper.selectProjectOverview();
        if (overviewMap == null) {
            overviewMap = Collections.emptyMap();
        }

        return new ProjectOverviewVO()
                .setTotalProjects(toLong(overviewMap.get("totalProjects")))
                .setNotStartedProjects(toLong(overviewMap.get("notStartedProjects")))
                .setOngoingProjects(toLong(overviewMap.get("ongoingProjects")))
                .setEndedProjects(toLong(overviewMap.get("endedProjects")));
    }

    /**
     * 兜底同步项目状态并补齐缓存失效闭环：project list/detail、authorized、overview、platform。
     */
    private void reconcileProjectStatuses(String scene) {


        try {
            LocalDateTime now = scoringClock.now().toLocalDateTime();
            List<Long> mismatchProjectIds = projectMapper.selectStatusMismatchProjectIds(now);
            if (mismatchProjectIds == null || mismatchProjectIds.isEmpty()) {
                return;
            }

            int updatedCount = projectMapper.syncStatusByNow(now);
            if (updatedCount <= 0) {
                return;
            }

            invalidateStatusChangeCaches(mismatchProjectIds, "reconcileProjectStatuses:" + scene);
            log.info("项目状态兜底同步完成: scene={}, updatedCount={}, affectedProjectCount={}",
                    scene, updatedCount, mismatchProjectIds.size());
        } catch (Exception e) {
            log.error("项目状态兜底同步异常: scene={}", scene, e);
        }
    }

    /**
     * 统一失效入口，一次清全链路缓存，确保数据一致性和完整的失效闭环，避免遗漏导致的脏数据风险。
     * @param projectIds
     * @param scene
     */
    private void invalidateStatusChangeCaches(List<Long> projectIds, String scene) {
        if (projectIds == null || projectIds.isEmpty()) {
            return;
        }

        Set<Long> distinctProjectIds = new HashSet<>(projectIds);
        projectCacheUtil.clearAllProjectListCache();
        projectCacheUtil.clearPlatformStatisticsCache();
        overviewCacheUtil.clearProjectOverviewCache();

        Set<Long> affectedUserIds = new HashSet<>();
        for (Long projectId : distinctProjectIds) {
            if (projectId == null) {
                continue;
            }
                projectCacheUtil.clearProjectDetailCache(projectId);
                List<ProjectScorer> scorers = scorerMapper.selectByProjectId(projectId);
                for (ProjectScorer scorer : scorers) {
                    if (scorer.getUserId() != null) {
                        affectedUserIds.add(scorer.getUserId());
                    }
                }
        }

        clearUserProjectCaches(new ArrayList<>(affectedUserIds), null, scene);
        log.info("项目状态缓存失效完成: scene={}, affectedProjectCount={}, affectedUserCount={}",
                scene, distinctProjectIds.size(), affectedUserIds.size());
    }

    private List<Long> collectStaleProjectIdsFromPage(ProjectPageVO pageVO) {
        if (pageVO == null || pageVO.getList() == null || pageVO.getList().isEmpty()) {
            return Collections.emptyList();
        }
        List<Long> staleProjectIds = new ArrayList<>();
        for (ProjectVO projectVO : pageVO.getList()) {
            if (projectVO == null || projectVO.getId() == null) {
                continue;
            }
            if (!isStatusFresh(projectVO.getStatus(), projectVO.getStartDate(), projectVO.getEndDate())) {
                staleProjectIds.add(projectVO.getId());
            }
        }
        return staleProjectIds;
    }

    private boolean isStatusFresh(String cachedStatus, LocalDateTime startDate, LocalDateTime endDate) {
        if (cachedStatus == null || startDate == null || endDate == null) {
            return false;
        }
        LocalDateTime now = scoringClock.now().toLocalDateTime();
        String expectedStatus;
        if (now.isBefore(startDate)) {
            expectedStatus = "not_started";
        } else if (ScoringClock.pastDeadline(now, endDate)) {
            expectedStatus = "ended";
        } else {
            expectedStatus = "ongoing";
        }
        return expectedStatus.equals(cachedStatus);
    }

    private String applySubmissionConfig(Project project, ProjectCreateDTO request) {
        return applySubmissionConfig(
                project,
                request.getAllowSubmission(),
                request.getSubmissionStartDate(),
                request.getSubmissionEndDate(),
                request.getSubmissionFileTypes(),
                request.getSubmissionPptTypes(),
                request.getSubmissionPptMode(),
                request.getSubmissionMaxSize(),
                request.getSubmissionPptMaxSize(),
                request.getSubmissionRequired(),
                request.getEnableAiScoring(),
                request.getEnableResubmit()
        );
    }

    private String applySubmissionConfig(Project currentProject, ProjectUpdateDTO request, Project targetProject) {
        return applySubmissionConfig(
                targetProject,
                request.getAllowSubmission() != null ? request.getAllowSubmission() : currentProject.getAllowSubmission(),
                request.getSubmissionStartDate() != null ? request.getSubmissionStartDate() : currentProject.getSubmissionStartDate(),
                request.getSubmissionEndDate() != null ? request.getSubmissionEndDate() : currentProject.getSubmissionEndDate(),
                request.getSubmissionFileTypes() != null ? request.getSubmissionFileTypes() : currentProject.getSubmissionFileTypes(),
                request.getSubmissionPptTypes() != null ? request.getSubmissionPptTypes() : currentProject.getSubmissionPptTypes(),
                request.getSubmissionPptMode() != null ? request.getSubmissionPptMode() : currentProject.getSubmissionPptMode(),
                request.getSubmissionMaxSize() != null ? request.getSubmissionMaxSize() : currentProject.getSubmissionMaxSize(),
                request.getSubmissionPptMaxSize() != null ? request.getSubmissionPptMaxSize() : currentProject.getSubmissionPptMaxSize(),
                request.getSubmissionRequired() != null ? request.getSubmissionRequired() : currentProject.getSubmissionRequired(),
                request.getEnableAiScoring() != null ? request.getEnableAiScoring() : currentProject.getEnableAiScoring(),
                request.getEnableResubmit() != null ? request.getEnableResubmit() : currentProject.getEnableResubmit()
        );
    }

    private String applySubmissionConfig(Project project,
                                         Boolean allowSubmission,
                                         LocalDateTime submissionStartDate,
                                         LocalDateTime submissionEndDate,
                                         String submissionFileTypes,
                                         String submissionPptTypes,
                                         String submissionPptMode,
                                         Long submissionMaxSize,
                                         Long submissionPptMaxSize,
                                         Boolean submissionRequired,
                                         Boolean enableAiScoring,
                                         Boolean enableResubmit) {
        if (submissionStartDate != null && submissionEndDate != null && submissionStartDate.isAfter(submissionEndDate)) {
            return "提交开始时间不能晚于截止时间";
        }

        Long effectiveSubmissionMaxSize = submissionMaxSize != null ? submissionMaxSize : DEFAULT_SUBMISSION_MAX_SIZE;
        if (effectiveSubmissionMaxSize <= 0) {
            return "项目文件大小限制必须大于0";
        }

        Long effectiveSubmissionPptMaxSize = submissionPptMaxSize != null ? submissionPptMaxSize : DEFAULT_SUBMISSION_PPT_MAX_SIZE;
        if (effectiveSubmissionPptMaxSize <= 0) {
            return "答辩文件大小限制必须大于0";
        }

        project.setAllowSubmission(Boolean.TRUE.equals(allowSubmission));
        project.setSubmissionStartDate(submissionStartDate);
        project.setSubmissionEndDate(submissionEndDate);
        project.setSubmissionFileTypes(normalizeSubmissionFileTypes(submissionFileTypes, DEFAULT_SUBMISSION_FILE_TYPES));
        project.setSubmissionPptTypes(normalizeSubmissionFileTypes(submissionPptTypes, DEFAULT_SUBMISSION_PPT_TYPES));
        project.setSubmissionPptMode(submissionPptMode);
        project.setSubmissionMaxSize(effectiveSubmissionMaxSize);
        project.setSubmissionPptMaxSize(effectiveSubmissionPptMaxSize);
        project.setSubmissionRequired(Boolean.TRUE.equals(submissionRequired));
        project.setEnableAiScoring(Boolean.TRUE.equals(enableAiScoring));
        project.setEnableResubmit(enableResubmit == null ? true : enableResubmit);
        return null;
    }

    private String normalizeSubmissionFileTypes(String rawTypes, String fallback) {
        String source = rawTypes;
        if (source == null || source.trim().isEmpty()) {
            source = fallback;
        }

        List<String> values = new ArrayList<>();
        for (String part : source.split(",")) {
            String normalized = part == null ? "" : part.trim().toLowerCase();
            if (!normalized.isEmpty() && !values.contains(normalized)) {
                values.add(normalized);
            }
        }

        if (values.isEmpty()) {
            return fallback;
        }
        return String.join(",", values);
    }

    private String normalizeMaliciousRuleType(String ruleType) {
        if (ruleType == null || ruleType.trim().isEmpty()) {
            return MALICIOUS_RULE_AUTO;
        }
        String normalized = ruleType.trim().toUpperCase();
        if (!MALICIOUS_RULE_AUTO.equals(normalized) && !MALICIOUS_RULE_THRESHOLD.equals(normalized)) {
            return null;
        }
        return normalized;
    }

    private void triggerProjectMaliciousRebuildAfterCommit(Long projectId, String ruleType,
                                                           BigDecimal scoreLower, BigDecimal scoreUpper) {
        if (projectId == null) {
            return;
        }

        Runnable rebuildTask = () -> projectMaliciousRebuildTaskService.rebuildProjectMaliciousFlagsAsync(
                projectId, ruleType, scoreLower, scoreUpper);

        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    rebuildTask.run();
                }
            });
            log.info("已注册项目恶意标记异步重算任务: projectId={}", projectId);
        } else {
            rebuildTask.run();
        }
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
}



