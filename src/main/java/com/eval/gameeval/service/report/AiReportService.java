package com.eval.gameeval.service.report;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.AiException;
import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.mapper.UserMapper;
import com.eval.gameeval.security.CurrentUserContext;
import com.eval.gameeval.service.report.export.ReportExportService;
import com.eval.gameeval.service.report.jobs.ReportJobs;
import com.eval.gameeval.service.report.jobs.ReportRow;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@RequiredArgsConstructor
public class AiReportService {
    private final ReportJobs jobs;
    private final ReportExportService exports;
    private final CurrentUserContext context;
    private final UserMapper users;
    private final AiProperties settings;
    private final ObjectMapper json;

    public record Report(String reportId, String projectId, String status, String createdAt, String asOf,
                         String errorCode, boolean retryable, ReportContent content) {}
    public record History(List<Report> items, long total, int page, int size) {}

    private long requireAdmin() {
        Long id = context.getCurrentUserId();
        var user = id == null ? null : users.selectById(id);
        if (user == null || !Boolean.TRUE.equals(user.getIsEnabled())
                || !("admin".equals(user.getRole()) || "super_admin".equals(user.getRole()))) {
            throw BusinessException.forbidden("无权访问统计报告");
        }
        if (!settings.reportAvailable()) throw AiException.unavailable();
        return id;
    }

    public Report create(long project, String key) {
        return view(jobs.create(requireAdmin(), project, key), true);
    }

    public Report retry(long project, long report, String key) {
        return view(jobs.retry(requireAdmin(), project, report, key), true);
    }

    public History history(long project, int page, int size) {
        requireAdmin();
        var items = jobs.list(project, page, size).stream().map(row -> view(row, false)).toList();
        return new History(items, jobs.count(project), page, size);
    }

    public Report detail(long project, long report) {
        requireAdmin();
        return view(jobs.get(project, report), true);
    }

    public byte[] export(long project, long report, String format) {
        Report saved = detail(project, report);
        if (saved.content() == null) throw new BusinessException(409, "报告尚未就绪", false);
        return exports.export(saved.reportId(), saved.asOf(), saved.content(), format);
    }

    private Report view(ReportRow row, boolean detail) {
        ReportContent content = null;
        if (detail && "READY".equals(row.status())) {
            try {
                content = json.readValue(row.contentJson(), ReportContent.class);
            } catch (JsonProcessingException | IllegalArgumentException invalid) {
                throw AiException.unavailable();
            }
        }
        return new Report(Long.toString(row.id()), Long.toString(row.projectId()), row.status(), row.createdAt(),
                row.asOf(), row.errorCode(), row.retryable(), content);
    }
}
