package com.eval.gameeval.service.impl;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.AiException;
import com.eval.gameeval.service.report.jobs.ReportCallGate;
import com.eval.gameeval.service.report.snapshot.ReportSnapshot;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
public class AiReportGenerator {
    private static final String SYSTEM = """
            你是教学统计报告编辑。请参考限制说明，按重要性选择摘要、复核线索和教学建议。
            每栏只返回该栏候选中的一至三个不同键，不输出正文，不跨栏，不改变事实。
            """;
    private final ObjectMapper json;
    private final AiProperties settings;
    private final AiProviderClient provider;

    public String generate(ReportSnapshot snapshot, ReportCallGate gate) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(settings.getReportTimeoutSeconds());
        var selections = new AiReportSelections(snapshot, json);
        for (int attempt = 1; attempt <= 2; attempt++) {
            String system = attempt == 1 ? SYSTEM : SYSTEM + "上次校验失败，请核对各栏的合法键及 JSON 结构。";
            int maxOutput = settings.getReportMaxOutputTokens();
            var body = provider.encode(system, selections.input(), selections.schema(), "statistics_report_v1", maxOutput);
            int current = attempt;
            long maxInput = body.length + 1024L;
            gate.reserve(attempt, maxInput + maxOutput);
            var response = provider.send(body, deadline, () -> gate.cancelUnsent(current));
            if ((response.inputTokens() != null && response.inputTokens() > maxInput)
                    || (response.outputTokens() != null && response.outputTokens() > maxOutput)) {
                // Contradictory usage cannot release the reservation or authorize a repair.
                gate.settle(attempt, null, null, maxOutput);
                throw AiException.unavailable();
            }
            gate.settle(attempt, response.inputTokens(), response.outputTokens(), maxOutput);
            if (response.truncated()) throw AiException.truncated();
            if (response.text() == null) throw AiException.unavailable();
            try {
                return json.writeValueAsString(selections.render(response.text()));
            } catch (IllegalArgumentException invalid) {
                if (attempt == 2 || response.inputTokens() == null) throw AiException.invalidOutput();
            } catch (JsonProcessingException failure) {
                throw AiException.unavailable();
            }
        }
        throw AiException.invalidOutput();
    }
}
