package com.eval.gameeval.service.impl;

import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.mapper.ClassroomPublicationMapper;
import com.eval.gameeval.mapper.PeerScoringMapper;
import com.eval.gameeval.mapper.ProjectMapper;
import com.eval.gameeval.mapper.UserMapper;
import com.eval.gameeval.models.DTO.Project.PeerRosterRequest;
import com.eval.gameeval.models.VO.PeerRosterVO;
import com.eval.gameeval.models.VO.PeerRosterVO.PeerRosterGroup;
import com.eval.gameeval.models.VO.PeerRosterVO.PeerRosterMember;
import com.eval.gameeval.security.CurrentUserContext;
import com.eval.gameeval.service.PeerRosterService;
import com.eval.gameeval.util.ProjectCacheUtil;
import com.eval.gameeval.util.ScoringOverviewCacheUtil;
import com.eval.gameeval.util.ScoringRecordCacheUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.HashSet;
import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class PeerRosterServiceImpl implements PeerRosterService {
    private final CurrentUserContext currentUser;
    private final UserMapper users;
    private final ProjectMapper projects;
    private final ClassroomPublicationMapper classroomPublications;
    private final PeerScoringMapper roster;
    private final ProjectCacheUtil projectCache;
    private final ScoringOverviewCacheUtil overviews;
    private final ScoringRecordCacheUtil records;

    @Override
    @Transactional
    public PeerRosterVO get(Long projectId) {
        requireAdmin();
        if (roster.lockProjectForShare(projectId) == null) {
            throw BusinessException.notFound("项目不存在");
        }
        return load(projectId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PeerRosterVO save(Long projectId, PeerRosterRequest request) {
        requireAdmin();
        // 与提交评分的项目共享锁互斥。取得排他锁后所有名单、评分查询均使用当前读。
        if (projects.lockProjectByIdForUpdate(projectId) == null) {
            throw BusinessException.notFound("项目不存在");
        }
        if (classroomPublications.selectAccess(projectId) != null) {
            throw BusinessException.conflict("课堂项目发布后保留当次作品组和互评名单");
        }
        PeerRosterVO before = load(projectId);
        validate(before, request);

        roster.advanceRevision(projectId);
        roster.deleteMembers(projectId);
        roster.insertMembers(projectId, request.members());
        PeerRosterVO saved = load(projectId);
        invalidateAfterCommit(projectId, saved.members());
        return saved;
    }

    private void requireAdmin() {
        Long userId = currentUser.getCurrentUserId();
        if (userId == null) {
            throw BusinessException.unauthorized("请先登录");
        }
        var user = users.selectById(userId);
        if (user == null || !Boolean.TRUE.equals(user.getIsEnabled())
                || !("admin".equals(user.getRole()) || "super_admin".equals(user.getRole()))) {
            throw BusinessException.forbidden("仅管理员可以管理互评名单");
        }
    }

    private PeerRosterVO load(Long projectId) {
        Long revision = roster.selectRevision(projectId);
        var groups = roster.selectGroups(projectId);
        var members = roster.selectMembers(projectId);
        boolean editable = groups.size() >= 2 && !members.isEmpty()
                && members.stream().allMatch(PeerRosterMember::available)
                && classroomPublications.selectAccess(projectId) == null
                && roster.selectAnyScore(projectId) == null;
        return new PeerRosterVO(projectId.toString(), revision != null, revision == null ? "0" : revision.toString(),
                editable, groups, members);
    }

    private void validate(PeerRosterVO before, PeerRosterRequest request) {
        if (!before.revision().equals(request.revision())) {
            throw new BusinessException(409, "名单已变更，请刷新后重新编辑", false);
        }
        if (before.groups().size() < 2 || before.members().isEmpty()) {
            throw BusinessException.badRequest("互评项目至少需要两个小组和一名评分人");
        }
        if (!before.members().stream().allMatch(PeerRosterMember::available)) {
            throw BusinessException.badRequest("评分人已删除或停用，请先核对项目评分人");
        }
        if (!before.editable()) {
            throw new BusinessException(409, "项目已有评分，无法开启互评或修改名单", false);
        }
        var groups = before.groups().stream().map(PeerRosterGroup::groupId).collect(Collectors.toSet());
        if (groups.size() != request.groupIds().size() || !groups.equals(new HashSet<>(request.groupIds()))) {
            throw new BusinessException(409, "作品组已变更，请刷新后重新编辑", false);
        }
        var unassigned = new HashSet<String>();
        before.members().forEach(member -> unassigned.add(member.userId()));
        for (var member : request.members()) {
            if (!unassigned.remove(member.userId())) {
                throw BusinessException.badRequest("评分人重复或不属于本项目");
            }
            if (member.reviewOnly() ? member.groupId() != null : !groups.contains(member.groupId())) {
                throw BusinessException.badRequest("请选择本项目的一个所属组，或单独标记为仅评审");
            }
        }
        if (!unassigned.isEmpty()) {
            throw BusinessException.badRequest("请为全部项目评分人指定归属或标为仅评审");
        }
    }

    private void invalidateAfterCommit(Long projectId, List<PeerRosterMember> members) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                projectCache.clearProjectDetailCache(projectId);
                projectCache.clearProjectGroupsCache(projectId);
                projectCache.clearProjectStatisticsCache(projectId);
                for (var member : members) {
                    Long userId = Long.valueOf(member.userId());
                    projectCache.clearAuthorizedProjectsCache(userId);
                    overviews.clearUserOverviewCache(userId);
                    records.clearUserProjectRecordsCache(projectId, userId);
                }
            }
        });
    }
}
