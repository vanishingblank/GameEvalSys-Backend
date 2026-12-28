package com.eval.gameeval.service.impl;

import com.eval.gameeval.mapper.*;
import com.eval.gameeval.models.DTO.Project.ProjectCreateDTO;
import com.eval.gameeval.models.DTO.Project.ProjectQueryDTO;
import com.eval.gameeval.models.VO.ProjectCreateVO;
import com.eval.gameeval.models.VO.ProjectPageVO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.entity.*;
import com.eval.gameeval.service.ScoringClock;
import com.eval.gameeval.util.OverviewCacheUtil;
import com.eval.gameeval.util.ProjectCacheUtil;
import com.eval.gameeval.util.ScoringOverviewCacheUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.test.util.ReflectionTestUtils;

import java.time.InstantSource;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * ProjectServiceImpl 单元测试
 * 黑盒：关注输入输出
 * 白盒：覆盖权限验证、数据校验、异常处理
 */
@ExtendWith(MockitoExtension.class)
class ProjectServiceImplTest {

    @Mock
    private ProjectMapper projectMapper;
    @Mock
    private ProjectGroupMapper groupMapper;
    @Mock
    private ProjectGroupInfoMapper groupInfoMapper;
    @Mock
    private ProjectScorerMapper scorerMapper;
    @Mock
    private ScoringStandardMapper standardMapper;
    @Mock
    private ScoringRecordMapper recordMapper;
    @Mock
    private UserMapper userMapper;
    @Mock
    private ReviewerGroupMemberMapper reviewerGroupMemberMapper;
    @Mock
    private ReviewerGroupMapper reviewerGroupMapper;
    @Mock
    private ProjectCacheUtil projectCacheUtil;
    @Mock
    private ScoringOverviewCacheUtil scoringOverviewCacheUtil;
    @Mock
    private OverviewCacheUtil overviewCacheUtil;
    @Mock
    private ProjectMaliciousRebuildTaskService projectMaliciousRebuildTaskService;

    @InjectMocks
    private ProjectServiceImpl projectService;

    private User adminUser;
    private User reviewerUser;
    private ScoringStandard standard;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(projectService, "scoringClock", new ScoringClock(InstantSource.system(), "Asia/Shanghai"));
        adminUser = new User();
        adminUser.setId(1L);
        adminUser.setUsername("admin");
        adminUser.setRole("admin");

        reviewerUser = new User();
        reviewerUser.setId(2L);
        reviewerUser.setUsername("reviewer");
        reviewerUser.setRole("reviewer");

        standard = new ScoringStandard();
        standard.setId(1L);
        standard.setName("标准A");
    }

    @Nested
    @DisplayName("黑盒测试：createProject")
    class CreateProject {

        @Test
        @DisplayName("Token无效 → 401")
        void nullUserIdShouldReturn401() {
            ResponseVO<ProjectCreateVO> result = projectService.createProject(null, new ProjectCreateDTO());
            assertThat(result.getCode()).isEqualTo(401);
        }

        @Test
        @DisplayName("非管理员创建 → 403")
        void nonAdminShouldReturn403() {
            when(userMapper.selectById(2L)).thenReturn(reviewerUser);
            ResponseVO<ProjectCreateVO> result = projectService.createProject(2L, new ProjectCreateDTO());
            assertThat(result.getCode()).isEqualTo(403);
        }

        @Test
        @DisplayName("用户不存在 → 403")
        void nonExistentUserShouldReturn403() {
            when(userMapper.selectById(99L)).thenReturn(null);
            ResponseVO<ProjectCreateVO> result = projectService.createProject(99L, new ProjectCreateDTO());
            assertThat(result.getCode()).isEqualTo(403);
        }

        @Test
        @DisplayName("打分标准不存在 → 400")
        void nonExistentStandardShouldReturn400() {
            when(userMapper.selectById(1L)).thenReturn(adminUser);
            when(standardMapper.selectById(anyLong())).thenReturn(null);

            ProjectCreateDTO request = new ProjectCreateDTO();
            request.setStandardId(999L);
            ResponseVO<ProjectCreateVO> result = projectService.createProject(1L, request);

            assertThat(result.getCode()).isEqualTo(400);
            assertThat(result.getMessage()).contains("打分标准");
        }

        @Test
        @DisplayName("管理员有效请求 → 应走完权限验证流程")
        void validRequestShouldValidatePermissions() {
            when(userMapper.selectById(1L)).thenReturn(adminUser);
            // 没有标准时返回400，说明权限验证通过
            ResponseVO<ProjectCreateVO> result = projectService.createProject(1L, new ProjectCreateDTO());
            assertThat(result.getCode()).isEqualTo(400);
        }
    }

    @Nested
    @DisplayName("白盒测试：项目查询 - 异常处理")
    class QueryProject {

        @Test
        @DisplayName("Token无效 → 401")
        void nullUserIdShouldReturn401() {
            ResponseVO<ProjectPageVO> result = projectService.getProjectList(null, new ProjectQueryDTO());
            assertThat(result.getCode()).isEqualTo(401);
        }

        @Test
        @DisplayName("Mapper抛出异常 → 返回500")
        void mapperExceptionShouldReturn500() {
            when(userMapper.selectById(1L)).thenReturn(new User().setRole("admin"));
            when(projectCacheUtil.getProjectListCache(any())).thenThrow(new RuntimeException("Cache error"));

            ResponseVO<ProjectPageVO> result = projectService.getProjectList(1L, new ProjectQueryDTO());
            assertThat(result.getCode()).isEqualTo(500);
        }
    }
}
