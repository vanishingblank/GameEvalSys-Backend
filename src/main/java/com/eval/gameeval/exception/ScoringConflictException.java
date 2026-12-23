package com.eval.gameeval.exception;

/**
 * 评分并发冲突异常。
 *
 * <p>响应契约：HTTP 200 + {@code code=409} + {@code retryable=true}。
 * 出现场景：并发首次提交命中 {@code uk_project_group_user} 唯一约束且无法自动转为修改、
 * 或行锁/唯一约束冲突重试后仍然失败。此时事务已完整回滚，不会产生部分写入；
 * 前端可安全重试同一请求（评分提交为幂等 upsert）。</p>
 */
public class ScoringConflictException extends BusinessException {

    private static final long serialVersionUID = 1L;

    public ScoringConflictException(String message) {
        super(409, message, true);
    }

    public ScoringConflictException(String message, Throwable cause) {
        super(409, message, true, cause);
    }
}
