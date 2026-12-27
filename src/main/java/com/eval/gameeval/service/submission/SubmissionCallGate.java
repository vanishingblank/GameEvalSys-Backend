package com.eval.gameeval.service.submission;

/** 每次模型调用（含一次修复）都必须单独预留并结算用量。 */
public interface SubmissionCallGate {
    void reserve(int attempt, long ceiling);
    void settle(int attempt, Long input, Long output, int outputLimit);
    void cancelUnsent(int attempt);
}
