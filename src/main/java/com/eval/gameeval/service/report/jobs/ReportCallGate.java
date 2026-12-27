package com.eval.gameeval.service.report.jobs;

/** Each dispatch, including a repair, requires its own committed reservation. */
public interface ReportCallGate {
    void reserve(int attempt, long ceiling);
    void settle(int attempt, Long input, Long output, int outputLimit);
    void cancelUnsent(int attempt);
}
