package com.eval.gameeval.service.report.snapshot;

public final class ReportSnapshotException extends RuntimeException {
    ReportSnapshotException(String code) {
        super(code);
    }

    public String code() {
        return getMessage();
    }
}
