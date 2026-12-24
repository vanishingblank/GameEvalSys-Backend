package com.eval.gameeval.service.report.jobs;

/** Internal row. API responses expose only approved fields, never the stored JSON directly. */
public record ReportRow(long id, long projectId, String status, String createdAt, String snapshotJson,
                        String contentJson, String errorCode, boolean retryable, String asOf) {}
