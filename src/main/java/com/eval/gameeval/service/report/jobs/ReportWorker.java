package com.eval.gameeval.service.report.jobs;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.AiException;
import com.eval.gameeval.service.impl.AiReportGenerator;
import com.eval.gameeval.service.report.jobs.ReportLeases.Lease;
import com.eval.gameeval.service.report.snapshot.ReportSnapshot;
import com.eval.gameeval.service.report.snapshot.ReportSnapshotException;
import com.eval.gameeval.service.report.snapshot.ReportSnapshotService;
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

import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Component
@RequiredArgsConstructor
@Slf4j
public class ReportWorker {
    private final ReportLeases leases;
    private final ReportSnapshotService snapshots;
    private final AiReportGenerator generator;
    private final ObjectMapper json;
    private final AiProperties settings;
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
        if (!settings.isReportWorkerEnabled()) return;
        if (workers != null && !workers.isShutdown()) return;
        int count = settings.reportAvailable() ? settings.getReportWorkers() : 1;
        ScheduledThreadPoolExecutor pool = new ScheduledThreadPoolExecutor(
                count, new CustomizableThreadFactory("ai-report-"));
        workers = pool;
        // Schedule only a fixed set of pollers. The database holds every queued task.
        for (int i = 0; i < count; i++) {
            pool.schedule(this::poll, settings.reportAvailable() ? 1 : UNAVAILABLE_POLL_SECONDS, TimeUnit.SECONDS);
        }
    }

    @PreDestroy
    void stop() {
        if (workers != null) workers.shutdownNow();
    }

    private void poll() {
        try {
            if (settings.isReportWorkerEnabled()) runNext();
        } catch (RuntimeException failure) {
            // Database failures leave a lease for recovery. Do not log SQL, prompts or upstream responses.
            log.warn("AI report worker interrupted, retrying after poll interval");
        } finally {
            // A disabled feature still needs to close abandoned tasks after a restart.
            if (workers != null && !workers.isShutdown()) {
                workers.schedule(this::poll, settings.reportAvailable() ? 1 : UNAVAILABLE_POLL_SECONDS,
                        TimeUnit.SECONDS);
            }
        }
    }

    @Scheduled(initialDelay = 60000, fixedDelay = 60000)
    void sweep() {
        try {
            leases.reapAbandoned();
        } catch (RuntimeException unavailable) {
            log.warn("AI report timeout cleanup unavailable");
        }
    }

    public boolean runNext() {
        Lease lease = leases.claim();
        if (lease == null) return false;
        try {
            ReportSnapshot snapshot;
            if (lease.snapshotJson() == null) {
                snapshot = snapshots.capture(lease.projectId());
                if (!leases.freeze(lease, json.writeValueAsString(snapshot))) throw AiException.unavailable();
            } else {
                snapshot = json.readValue(lease.snapshotJson(), ReportSnapshot.class);
            }
            if (!leases.renew(lease)) throw AiException.unavailable();
            String content = generator.generate(snapshot, new ReportCallGate() {
                public void reserve(int attempt, long ceiling) { leases.reserve(lease, attempt, ceiling); }
                public void settle(int attempt, Long input, Long output, int outputLimit) {
                    leases.settle(lease, attempt, input, output, outputLimit);
                }
                public void cancelUnsent(int attempt) { leases.cancelUnsent(lease, attempt); }
            });
            leases.publish(lease, content);
        } catch (ReportSnapshotException failure) {
            leases.fail(lease, failure.code());
        } catch (AiException failure) {
            leases.fail(lease, failure.getErrorCode());
        } catch (RuntimeException | JsonProcessingException failure) {
            leases.fail(lease, "AI_UNAVAILABLE");
        }
        return true;
    }
}
