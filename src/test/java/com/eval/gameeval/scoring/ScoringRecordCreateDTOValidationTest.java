package com.eval.gameeval.scoring;

import com.eval.gameeval.models.DTO.Scoring.ScoringRecordCreateDTO;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * B03（Issue #28）评分请求 DTO Bean Validation 单元测试。
 *
 * <p>DTO 只负责结构校验（非空、列表非空、嵌套 @Valid）；指标归属、完整性、范围、精度等
 * 依赖数据库动态规则的校验由 {@code ScoringRecordServiceImpl} 在写库前完成。</p>
 */
@DisplayName("B03 评分请求 DTO 校验单元测试")
class ScoringRecordCreateDTOValidationTest {

    private static ValidatorFactory validatorFactory;
    private static Validator validator;

    @BeforeAll
    static void initValidator() {
        validatorFactory = Validation.buildDefaultValidatorFactory();
        validator = validatorFactory.getValidator();
    }

    @AfterAll
    static void closeValidator() {
        validatorFactory.close();
    }

    @Test
    @DisplayName("U-B03-DTO-01: 结构完整的评分请求通过 Bean Validation")
    void validRequestShouldPassValidation() {
        ScoringRecordCreateDTO request = validRequest();

        assertThat(validator.validate(request)).isEmpty();
    }

    @Test
    @DisplayName("U-B03-DTO-02: scores 为 null 或空列表 → 校验失败（打分列表不能为空）")
    void nullOrEmptyScoresShouldFailValidation() {
        ScoringRecordCreateDTO nullScores = validRequest().setScores(null);
        Set<ConstraintViolation<ScoringRecordCreateDTO>> nullViolations = validator.validate(nullScores);
        assertThat(messages(nullViolations)).contains("打分列表不能为空");

        ScoringRecordCreateDTO emptyScores = validRequest().setScores(new ArrayList<>());
        Set<ConstraintViolation<ScoringRecordCreateDTO>> emptyViolations = validator.validate(emptyScores);
        assertThat(messages(emptyViolations)).contains("打分列表不能为空");
    }

    @Test
    @DisplayName("U-B03-DTO-03: 嵌套明细缺少指标ID或分数 → 校验失败")
    void nestedScoresShouldBeValidated() {
        ScoringRecordCreateDTO request = validRequest();
        request.getScores().add(new ScoringRecordCreateDTO.ScoreDTO().setIndicatorId(null).setScore(new BigDecimal("1.00")));
        request.getScores().add(new ScoringRecordCreateDTO.ScoreDTO().setIndicatorId(9003L).setScore(null));

        Set<ConstraintViolation<ScoringRecordCreateDTO>> violations = validator.validate(request);

        assertThat(messages(violations)).contains("指标ID不能为空", "打分值不能为空");
        assertThat(propertyPaths(violations)).anyMatch(path -> path.contains("indicatorId"))
                .anyMatch(path -> path.contains("score"));
    }

    @Test
    @DisplayName("U-B03-DTO-04: 项目ID/小组ID为空 → 校验失败")
    void missingProjectOrGroupShouldFailValidation() {
        ScoringRecordCreateDTO request = validRequest().setProjectId(null).setGroupId(null);

        Set<ConstraintViolation<ScoringRecordCreateDTO>> violations = validator.validate(request);

        assertThat(messages(violations)).contains("项目ID不能为空", "小组信息ID不能为空");
    }

    @Test
    @DisplayName("U-B03-DTO-05: DTO 不含 totalScore 字段；客户端传入的 totalScore 在反序列化时被忽略")
    void clientTotalScoreShouldNotBePartOfDto() throws Exception {
        List<String> fieldNames = new ArrayList<>();
        for (Field field : ScoringRecordCreateDTO.class.getDeclaredFields()) {
            fieldNames.add(field.getName());
        }
        assertThat(fieldNames).doesNotContain("totalScore");

        ObjectMapper objectMapper = Jackson2ObjectMapperBuilder.json().build();
        String json = "{\"projectId\":9001,\"groupId\":9001,\"totalScore\":999.99,"
                + "\"scores\":[{\"indicatorId\":9001,\"score\":0},"
                + "{\"indicatorId\":9002,\"score\":10.50},"
                + "{\"indicatorId\":9003,\"score\":5}]}";
        ScoringRecordCreateDTO request = objectMapper.readValue(json, ScoringRecordCreateDTO.class);

        assertThat(request.getProjectId()).isEqualTo(9001L);
        assertThat(request.getGroupId()).isEqualTo(9001L);
        assertThat(request.getScores()).hasSize(3);
        assertThat(request.getScores().get(0).getScore()).isEqualByComparingTo("0");
        assertThat(request.getScores().get(1).getScore()).isEqualByComparingTo("10.50");
        assertThat(request.getScores().get(2).getScore()).isEqualByComparingTo("5");
        assertThat(validator.validate(request)).isEmpty();
    }

    @Test
    @DisplayName("U-B03-DTO-06: 边界值 0 与小数可进入服务层（范围/精度由服务层结合指标动态校验）")
    void boundaryValuesAreAcceptedByBeanValidation() {
        ScoringRecordCreateDTO request = validRequest();
        request.getScores().get(0).setScore(BigDecimal.ZERO);
        request.getScores().get(1).setScore(new BigDecimal("20.00"));
        request.getScores().get(2).setScore(new BigDecimal("5.00"));

        assertThat(validator.validate(request)).isEmpty();
    }

    private ScoringRecordCreateDTO validRequest() {
        List<ScoringRecordCreateDTO.ScoreDTO> scores = new ArrayList<>();
        scores.add(new ScoringRecordCreateDTO.ScoreDTO().setIndicatorId(9001L).setScore(new BigDecimal("8.50")));
        scores.add(new ScoringRecordCreateDTO.ScoreDTO().setIndicatorId(9002L).setScore(new BigDecimal("10.00")));
        scores.add(new ScoringRecordCreateDTO.ScoreDTO().setIndicatorId(9003L).setScore(new BigDecimal("5.00")));
        ScoringRecordCreateDTO request = new ScoringRecordCreateDTO();
        request.setProjectId(9001L);
        request.setGroupId(9001L);
        request.setScores(scores);
        return request;
    }

    private List<String> messages(Set<? extends ConstraintViolation<?>> violations) {
        return violations.stream()
                .map(ConstraintViolation::getMessage)
                .collect(Collectors.toList());
    }

    private List<String> propertyPaths(Set<? extends ConstraintViolation<?>> violations) {
        return violations.stream()
                .map(violation -> violation.getPropertyPath().toString())
                .collect(Collectors.toList());
    }
}
