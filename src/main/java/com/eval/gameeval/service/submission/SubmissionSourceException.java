package com.eval.gameeval.service.submission;

public class SubmissionSourceException extends RuntimeException {
    private final String code;

    public SubmissionSourceException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
