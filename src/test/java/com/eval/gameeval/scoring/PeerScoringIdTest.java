package com.eval.gameeval.scoring;

import com.eval.gameeval.models.VO.GroupPageVO;
import com.eval.gameeval.models.VO.GroupVO;
import com.eval.gameeval.models.VO.UserDetailVO;
import com.eval.gameeval.models.VO.ProjectCreateVO;
import com.eval.gameeval.models.VO.ProjectVO;
import com.eval.gameeval.models.VO.ReviewerGroupPageVO;
import com.eval.gameeval.models.VO.ReviewerGroupVO;
import com.eval.gameeval.models.VO.ScoringRecordVO;
import com.eval.gameeval.models.VO.UserPageVO;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PeerScoringIdTest {
    private static final long FIRST = 9007199254740992L;
    private static final long SECOND = FIRST + 1;
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void newlyCreatedProjectCanBeUsedForRosterSetupWithoutRounding() {
        JsonNode node = json.valueToTree(new ProjectCreateVO().setId(SECOND).setCreatorId(FIRST)
                .setReviewerGroupId(SECOND).setGroupIds(List.of(FIRST)).setScorerIds(List.of(SECOND)));
        assertThat(node.path("id").textValue()).isEqualTo(Long.toString(SECOND));
        assertThat(node.path("creatorId").textValue()).isEqualTo(Long.toString(FIRST));
        assertThat(node.path("reviewerGroupId").textValue()).isEqualTo(Long.toString(SECOND));
        assertThat(node.at("/groupIds/0").textValue()).isEqualTo(Long.toString(FIRST));
        assertThat(node.at("/scorerIds/0").textValue()).isEqualTo(Long.toString(SECOND));
    }

    @Test
    void projectAndBothMembershipListsPreserveAdjacentIdentifiers() {
        JsonNode project = json.valueToTree(new ProjectVO().setId(SECOND).setCreatorId(FIRST)
                .setGroupIds(List.of(FIRST, SECOND)).setScorerIds(List.of(SECOND, FIRST)));
        assertThat(project.path("id").textValue()).isEqualTo(Long.toString(SECOND));
        assertThat(project.path("creatorId").textValue()).isEqualTo(Long.toString(FIRST));
        assertThat(project.at("/groupIds/0").textValue()).isEqualTo(Long.toString(FIRST));
        assertThat(project.at("/groupIds/1").textValue()).isEqualTo(Long.toString(SECOND));
        assertThat(project.at("/scorerIds/0").textValue()).isEqualTo(Long.toString(SECOND));
        assertThat(project.at("/scorerIds/1").textValue()).isEqualTo(Long.toString(FIRST));
    }

    @Test
    void projectEditorPreservesIdsFromBothSelectors() {
        JsonNode group = json.valueToTree(new GroupPageVO.GroupVO().setId(SECOND).setProjectId(FIRST));
        JsonNode member = json.valueToTree(new UserDetailVO().setId(SECOND));
        assertThat(group.path("id").textValue()).isEqualTo(Long.toString(SECOND));
        assertThat(group.path("projectId").textValue()).isEqualTo(Long.toString(FIRST));
        assertThat(member.path("id").textValue()).isEqualTo(Long.toString(SECOND));
    }

    @Test
    void studentSearchKeepsAdjacentIdsDistinctAcrossPages() throws Exception {
        var firstPage = new UserPageVO().setPage(1).setTotal(2L).setList(List.of(
                new UserPageVO.UserVO().setId(FIRST).setReviewerGroupIds(List.of(SECOND))));
        var nextPage = new UserPageVO().setPage(2).setTotal(2L).setList(List.of(
                new UserPageVO.UserVO().setId(SECOND).setReviewerGroupIds(List.of(FIRST))));
        JsonNode first = json.valueToTree(firstPage);
        JsonNode next = json.valueToTree(nextPage);
        assertThat(first.at("/list/0/id").textValue()).isEqualTo(Long.toString(FIRST));
        assertThat(next.at("/list/0/id").textValue()).isEqualTo(Long.toString(SECOND));
        assertThat(first.at("/list/0/reviewerGroupIds/0").textValue()).isEqualTo(Long.toString(SECOND));
        assertThat(next.at("/list/0/reviewerGroupIds/0").textValue()).isEqualTo(Long.toString(FIRST));
        assertThat(json.treeToValue(first, UserPageVO.class)).isEqualTo(firstPage);
        assertThat(json.treeToValue(next, UserPageVO.class)).isEqualTo(nextPage);
    }

    @Test
    void reviewerGroupOptionsKeepGroupAndMembershipIdsAsText() throws Exception {
        var reviewerGroup = new ReviewerGroupPageVO.ReviewerGroupVO().setId(SECOND)
                .setCreatorId(FIRST).setMemberIds(List.of(FIRST, SECOND));
        var page = new ReviewerGroupPageVO().setTotal(1L).setList(List.of(reviewerGroup));
        JsonNode node = json.valueToTree(page);
        assertThat(node.at("/list/0/id").textValue()).isEqualTo(Long.toString(SECOND));
        assertThat(node.at("/list/0/creatorId").textValue()).isEqualTo(Long.toString(FIRST));
        assertThat(node.at("/list/0/memberIds/0").textValue()).isEqualTo(Long.toString(FIRST));
        assertThat(node.at("/list/0/memberIds/1").textValue()).isEqualTo(Long.toString(SECOND));
        assertThat(json.treeToValue(node, ReviewerGroupPageVO.class)).isEqualTo(page);
    }

    @Test
    void reviewerGroupDetailsPreserveMembershipWhenReopeningTheSelector() throws Exception {
        var group = new ReviewerGroupVO().setId(SECOND).setCreatorId(FIRST).setMemberIds(List.of(FIRST, SECOND));
        JsonNode node = json.valueToTree(group);
        assertThat(node.path("id").textValue()).isEqualTo(Long.toString(SECOND));
        assertThat(node.path("creatorId").textValue()).isEqualTo(Long.toString(FIRST));
        assertThat(node.at("/memberIds/0").textValue()).isEqualTo(Long.toString(FIRST));
        assertThat(node.at("/memberIds/1").textValue()).isEqualTo(Long.toString(SECOND));
        assertThat(json.treeToValue(node, ReviewerGroupVO.class)).isEqualTo(group);
    }

    @Test
    void groupAndRelationStayDistinct() {
        JsonNode group = json.valueToTree(new GroupVO().setId(FIRST).setProjectId(SECOND).setRelationId(SECOND));
        assertThat(group.path("id").textValue()).isEqualTo(Long.toString(FIRST));
        assertThat(group.path("projectId").textValue()).isEqualTo(Long.toString(SECOND));
        assertThat(group.path("relationId").textValue()).isEqualTo(Long.toString(SECOND));
    }

    @Test
    void scoreAndIndicatorIdsAreTextWhileScoresRemainNumeric() throws Exception {
        var detail = new ScoringRecordVO.ScoreVO().setIndicatorId(SECOND).setScore(BigDecimal.TEN);
        var record = new ScoringRecordVO().setId(SECOND).setProjectId(FIRST).setGroupId(SECOND)
                .setUserId(FIRST).setScores(List.of(detail)).setTotalScore(BigDecimal.TEN);
        JsonNode node = json.readTree(json.writeValueAsBytes(record));
        for (String key : List.of("id", "groupId")) {
            assertThat(node.path(key).textValue()).isEqualTo(Long.toString(SECOND));
        }
        for (String key : List.of("projectId", "userId")) {
            assertThat(node.path(key).textValue()).isEqualTo(Long.toString(FIRST));
        }
        assertThat(node.at("/scores/0/indicatorId").textValue()).isEqualTo(Long.toString(SECOND));
        assertThat(node.at("/scores/0/score").isNumber()).isTrue();
        assertThat(node.path("totalScore").isNumber()).isTrue();
        assertThat(json.treeToValue(node, ScoringRecordVO.class)).isEqualTo(record);
    }
}
