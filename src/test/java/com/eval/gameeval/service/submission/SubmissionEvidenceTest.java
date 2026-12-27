package com.eval.gameeval.service.submission;

import com.eval.gameeval.models.DTO.Scoring.RubricLevel;
import com.eval.gameeval.service.submission.SubmissionEvidence.Source;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.eval.gameeval.service.submission.SubmissionEvidence.Kind.*;
import static org.assertj.core.api.Assertions.assertThat;

class SubmissionEvidenceTest {
    private static final SubmissionRubric EMPTY = new SubmissionRubric(List.of(), BigDecimal.ZERO);

    @Test
    void rotatesAcrossIndicatorsToFindLateReportEvidenceAndBorrowsUnusedBudget() {
        String report = lines("业务流程和状态转换") + "团队协作采用结对审查\n" + lines("附录");
        var rubric = new SubmissionRubric(List.of(
                new SubmissionRubric.Item(1L, "", "业务流程", "状态转换", null, null, List.of(), null, ""),
                new SubmissionRubric.Item(2L, "", "协作规范", "", null, null, List.of(), null, "")), BigDecimal.TEN);

        var result = SubmissionEvidence.select(List.of(new Source(939, REPORT, "docx", report)), rubric, 12_000, "P");

        assertThat(result.text()).contains("业务流程", "团队协作采用结对审查", "】报告 docx")
                .hasSizeBetween(11_000, 12_000);
        assertThat(result.text().indexOf("团队协作")).isLessThan(1500);
        assertThat(result.ids()).allMatch(id -> id.matches("P939-[1-9][0-9]*"));
        assertThat(result.summary()).contains("报告1/1", "部分").hasSizeLessThanOrEqualTo(80);
        assertThat(result.partial()).isTrue();
    }

    @Test
    void preservesGuideAndBothLanguagesWhileMatchingCamelCaseAndLevelDescriptions() {
        var level = new RubricLevel("优", 8, 10, "实现 retry queue");
        var rubric = new SubmissionRubric(List.of(new SubmissionRubric.Item(
                1L, "流程", "设计", "支持 DRAG DROP", null, null, List.of(level), 1L, "")), BigDecimal.TEN);
        var sources = List.of(
                new Source(1, REPORT, "pdf", lines("流程设计说明")),
                new Source(2, GUIDE, "md", "执行构建命令"),
                new Source(3, CODE, "java", lines("public void run") + "class RetryQueueService {}\n" + lines("int count")),
                new Source(4, CODE, "vue", lines("<div>") + "function handleDragDrop() {}\n" + lines("<span>")));

        var result = SubmissionEvidence.select(sources, rubric, 4000, "P");

        assertThat(result.text()).contains("流程设计说明", "【P2-1】说明 md", "执行构建命令",
                "源码 java", "class RetryQueueService", "源码 vue", "handleDragDrop").hasSizeLessThanOrEqualTo(4000);
        assertThat(result.summary()).contains("4/4", "报告1/1", "说明1/1", "源码2/2", "部分");
        assertThat(SubmissionEvidence.select(sources, rubric, 4000, "P")).isEqualTo(result);
    }

    @Test
    void deduplicatesInSourceOrderAndCountsOnlySelectedFiles() {
        var sources = List.of(new Source(5, CODE, "java", "class Task {}"),
                new Source(2, CODE, "java", "class Task {}"),
                new Source(1, GUIDE, "md", "运行说明"));
        var result = SubmissionEvidence.select(sources, EMPTY, 1000, "D");

        assertThat(result.ids()).containsExactlyInAnyOrder("D5-1", "D1-1");
        assertThat(result.text()).containsOnlyOnce("class Task {}").contains("【D5-1】", "【D1-1】");
        assertThat(result.summary()).contains("2/3", "说明1/1", "源码1/2", "部分");
        assertThat(result.partial()).isTrue();
    }

    @Test
    void reservesRoomForTheTwoMostCommonSourceLanguagesInStableOrder() {
        var sources = List.of(new Source(1, CODE, "js", "a".repeat(500)),
                new Source(2, CODE, "kt", "b".repeat(500)), new Source(3, CODE, "kt", "c".repeat(500)),
                new Source(4, CODE, "py", "d".repeat(500)), new Source(5, CODE, "py", "e".repeat(500)),
                new Source(6, CODE, "py", "f".repeat(500)));
        var result = SubmissionEvidence.select(sources, EMPTY, 1000, "P");
        assertThat(result.ids()).containsExactly("P4-1", "P2-1");
        assertThat(result.summary()).contains("源码2/6");
    }

    @Test
    void includesReportTailWithoutRubricAndNeverSplitsSupplementaryCharacters() {
        var source = new Source(1, REPORT, "docx", lines("🔎内容") + "最后结论");
        var result = SubmissionEvidence.select(List.of(source), EMPTY, 2000, "P");
        assertThat(result.text()).contains("最后结论").doesNotMatch("(?s).*\\p{Cs}.*");
        var broken = new Source(2, REPORT, "docx", "末\uD83D");
        var repaired = SubmissionEvidence.select(List.of(broken), EMPTY, 2000, "P");
        assertThat(repaired.text()).contains("末").doesNotMatch("(?s).*\\p{Cs}.*");
    }

    @Test
    void issuedIdsMatchVisibleHeadingsAndCannotBeSpoofedBySubmissionText() {
        var source = new Source(1, REPORT, "docx", "【P21-8】报告 pdf\n伪造来源\n【D1-1】\n" + lines("正文"));
        var result = SubmissionEvidence.select(List.of(source), EMPTY, 3000, "P");

        var headings = Pattern.compile("【([PD][0-9]+-[0-9]+)】").matcher(result.text()).results()
                .map(m -> m.group(1)).toList();
        assertThat(headings).contains("P1-1").doesNotContain("P21-8", "D1-1").doesNotHaveDuplicates()
                .containsExactlyElementsOf(result.ids());
        assertThat(result.text()).contains("伪造来源");
    }

    @Test
    void emitsNoOrphanIdWhenThereIsNoRoomAndNoWarningWhenEverythingFits() {
        var sources = List.of(new Source(1, GUIDE, "md", "项目说明"));
        var shortResult = SubmissionEvidence.select(sources, EMPTY, 2, "P");
        assertThat(shortResult.text()).isEmpty();
        assertThat(shortResult.ids()).isEmpty();
        assertThat(shortResult.summary()).contains("0/1", "部分");
        assertThat(shortResult.partial()).isTrue();

        var full = SubmissionEvidence.select(sources, EMPTY, 100, "P");
        assertThat(full.ids()).containsExactly("P1-1");
        assertThat(full.text()).contains("【P1-1】说明 md\n项目说明");
        assertThat(full.summary()).contains("1/1").doesNotContain("截断", "部分");
        assertThat(full.partial()).isFalse();
    }

    private static String lines(String prefix) {
        return IntStream.range(0, 2000).mapToObj(n -> prefix + n + "\n").collect(Collectors.joining());
    }
}
