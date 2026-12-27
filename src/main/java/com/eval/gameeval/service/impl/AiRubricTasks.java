package com.eval.gameeval.service.impl;

import com.eval.gameeval.exception.AiException;
import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.models.DTO.Scoring.AiRubricDraft.Result;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongFunction;

/** Drafts stay in memory only. The caller's identity is captured before leaving the request thread. */
@Service
@RequiredArgsConstructor
public class AiRubricTasks {
    private static final long TTL = TimeUnit.MINUTES.toNanos(3);
    private static final int MAX_TASKS = 64;
    private final AiGenerationService generation;
    private final Map<String, Task> tasks = new HashMap<>();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(0, 20, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), new CustomizableThreadFactory("ai-draft-wait-"));

    public record TaskStatus(String taskId, String status, Result result) {}
    private record Task(long owner, long expires, Future<Result> result) {}

    public TaskStatus start(LongFunction<Result> action) {
        long owner = generation.draftUser();
        String id = UUID.randomUUID().toString();
        synchronized (tasks) {
            expire();
            if (tasks.size() >= MAX_TASKS) throw AiException.unavailable();
            try {
                var future = workers.submit(() -> action.apply(owner));
                tasks.put(id, new Task(owner, System.nanoTime() + TTL, future));
            } catch (RejectedExecutionException busy) {
                throw AiException.unavailable();
            }
        }
        return new TaskStatus(id, "PENDING", null);
    }

    public TaskStatus status(String id) {
        long owner = generation.draftUser();
        generation.checkAccess(owner);
        Task task;
        synchronized (tasks) {
            task = tasks.get(id);
        }
        if (task == null || task.owner() != owner || task.expires() - System.nanoTime() <= 0) {
            throw BusinessException.notFound("草稿任务不存在或已过期");
        }
        if (!task.result().isDone()) return new TaskStatus(id, "PENDING", null);
        try {
            return new TaskStatus(id, "READY", task.result().get());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw AiException.unavailable();
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof AiException ai) throw ai;
            if (failed.getCause() instanceof BusinessException business) throw business;
            throw AiException.unavailable();
        }
    }

    @Scheduled(fixedDelay = 15000)
    void expire() {
        synchronized (tasks) {
            long now = System.nanoTime();
            tasks.values().removeIf(task -> task.expires() - now <= 0);
        }
    }

    @PreDestroy
    void close() {
        workers.shutdownNow();
    }
}
