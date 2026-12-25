package com.eval.gameeval.service.submission;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.AiException;
import com.eval.gameeval.mapper.ProjectMapper;
import com.eval.gameeval.models.entity.Project;
import com.eval.gameeval.models.entity.SubmissionRecord;
import com.eval.gameeval.service.impl.AiSubmissionGrader;
import com.eval.gameeval.service.submission.SubmissionGradeLeases.Lease;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 后台评分执行器；请求线程只登记任务。模型调用与文件提取都在 worker 中执行。 */
@Component
@RequiredArgsConstructor
@Slf4j
public class SubmissionGradeWorker {
    private final SubmissionGradeLeases leases;
    private final SubmissionGradeJobs jobs;
    private final SubmissionRubricLoader rubrics;
    private final SubmissionContentExtractor extractor;
    private final AiSubmissionGrader grader;
    private final ProjectMapper projects;
    private final AiProperties settings;
    private final ObjectMapper json;
    private ScheduledThreadPoolExecutor workers;

    private static final long UNAVAILABLE_POLL_SECONDS = 5;

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        ensureStarted();
    }

    /**
     * 启动未运行时按当前配置创建轮询线程（供界面保存后按需启动）。已启动时不重建，
     * 因此工作线程数调整需重启后端后完全生效；开关/额度/租约等其余参数实时生效。
     */
    public synchronized void ensureStarted() {
        if (!settings.isSubmissionWorkerEnabled()) return;
        if (workers != null && !workers.isShutdown()) return;
        int count = settings.submissionAvailable() ? settings.getSubmissionWorkers() : 1;
        ScheduledThreadPoolExecutor pool = new ScheduledThreadPoolExecutor(
                count, new CustomizableThreadFactory("ai-submission-"));
        workers = pool;
        for (int i = 0; i < count; i++) {
            pool.schedule(this::poll, settings.submissionAvailable() ? 1 : UNAVAILABLE_POLL_SECONDS, TimeUnit.SECONDS);
        }
    }

    @PreDestroy
    void stop() {
        if (workers != null) workers.shutdownNow();
    }

    private void poll() {
        try {
            if (settings.isSubmissionWorkerEnabled()) runNext();
        } catch (RuntimeException failure) {
            // 数据库异常会留下租约供清理；不记录 SQL、提示词、文件内容或上游响应。
            log.warn("AI submission worker interrupted, retrying after poll interval");
        } finally {
            if (workers != null && !workers.isShutdown()) {
                workers.schedule(this::poll, settings.submissionAvailable() ? 1 : UNAVAILABLE_POLL_SECONDS,
                        TimeUnit.SECONDS);
            }
        }
    }

    @Scheduled(initialDelay = 60000, fixedDelay = 60000)
    void sweep() {
        try {
            leases.reapAbandoned();
        } catch (RuntimeException unavailable) {
            log.warn("AI submission timeout cleanup unavailable");
        }
    }

    public boolean runNext() {
        Lease lease = leases.claim();
        if (lease == null) return false;
        try {
            if (!jobs.submissionActive(lease.submissionId(), lease.inputHash())) {
                leases.fail(lease, "AI_ACCESS_REVOKED");
                return true;
            }
            if (!leases.renew(lease)) return true;

            SubmissionRecord record = jobs.currentRecord(lease.submissionId());
            Project project = record == null ? null : projects.selectById(record.getProjectId());
            if (record == null || project == null) {
                leases.fail(lease, "AI_SOURCE_UNAVAILABLE");
                return true;
            }
            Optional<SubmissionRubric> rubric = rubrics.load(project.getStandardId());
            if (rubric.isEmpty()) {
                leases.fail(lease, "AI_RUBRIC_UNAVAILABLE");
                return true;
            }

            SubmissionContentExtractor.Extracted extracted;
            try {
                extracted = extractor.extract(record);
            } catch (SubmissionSourceException failure) {
                leases.fail(lease, failure.code());
                return true;
            }

            if (!leases.renew(lease)) return true;
            String input = grader.input(rubric.get(), project, record, extracted);
            String content = serialize(grader.generate(rubric.get(), input, new SubmissionCallGate() {
                @Override
                public void reserve(int attempt, long ceiling) {
                    leases.reserve(lease, attempt, ceiling);
                }

                @Override
                public void settle(int attempt, Long inputTokens, Long outputTokens) {
                    leases.settle(lease, attempt, inputTokens, outputTokens);
                }

                @Override
                public void cancelUnsent(int attempt) {
                    leases.cancelUnsent(lease, attempt);
                }
            }));
            leases.publish(lease, content);
        } catch (SubmissionSourceException failure) {
            leases.fail(lease, failure.code());
        } catch (AiException failure) {
            leases.fail(lease, failure.getErrorCode());
        } catch (RuntimeException failure) {
            leases.fail(lease, "AI_UNAVAILABLE");
        }
        return true;
    }

    private String serialize(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
