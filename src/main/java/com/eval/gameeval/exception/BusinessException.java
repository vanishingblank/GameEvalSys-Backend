package com.eval.gameeval.exception;

/**
 * 业务异常。
 *
 * <p>由 {@link GlobalExceptionHandler} 统一转换为 {@code ResponseVO}：HTTP 状态保持 200，
 * 业务结果放在响应体 {@code code} 中（400/401/403/404/409 等），与评分接口既有的
 * “HTTP 200 + 业务码”返回风格保持一致。</p>
 *
 * <p>抛出该异常会使 {@code @Transactional} 方法回滚，避免“已写入部分数据但返回业务错误”的情况。</p>
 */
public class BusinessException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int code;

    /**
     * 是否可安全重试；为空表示该响应不携带 retryable 字段。
     */
    private final Boolean retryable;

    public BusinessException(int code, String message) {
        this(code, message, null, null);
    }

    public BusinessException(int code, String message, boolean retryable) {
        this(code, message, retryable, null);
    }

    public BusinessException(int code, String message, Boolean retryable, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.retryable = retryable;
    }

    public static BusinessException badRequest(String message) {
        return new BusinessException(400, message);
    }

    public static BusinessException unauthorized(String message) {
        return new BusinessException(401, message);
    }

    public static BusinessException forbidden(String message) {
        return new BusinessException(403, message);
    }

    public static BusinessException notFound(String message) {
        return new BusinessException(404, message);
    }

    public static BusinessException conflict(String message) {
        return new BusinessException(409, message, true);
    }

    public int getCode() {
        return code;
    }

    public Boolean getRetryable() {
        return retryable;
    }
}
