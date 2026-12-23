package com.eval.gameeval.models.VO;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;

/**
 * 通用响应VO
 *
 * @param <T> 数据类型
 */
@Data
@NoArgsConstructor
@Accessors(chain = true)
public class ResponseVO<T> implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;
    /**
     * 响应码
     * 200: 成功
     * 400: 参数错误
     * 401: 未授权
     * 403: 权限不足
     * 404: 资源不存在
     * 409: 并发冲突（可重试）
     * 500: 服务器错误
     */
    private Integer code;

    /**
     * 响应消息
     */
    private String message;

    /**
     * 响应数据
     */
    private T data;

    /**
     * 是否可安全重试（仅冲突类响应会显式返回；为空时不在 JSON 中输出，保持既有响应结构兼容）。
     *
     * <p>约定：code=409 且 retryable=true 表示同一请求可以安全重试（评分提交为幂等 upsert，
     * 重试不会产生重复记录）；retryable=false 表示需要刷新/修正数据后再操作。</p>
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Boolean retryable;

    /**
     * 构造方法
     */
    public ResponseVO(Integer code, String message, T data) {
        this.code = code;
        this.message = message;
        this.data = data;
    }

    /**
     * 成功响应 - 无数据
     */
    public static <T> ResponseVO<T> success() {
        return new ResponseVO<>(200, "操作成功", null);
    }

    /**
     * 成功响应 - 有数据
     */
    public static <T> ResponseVO<T> success(T data) {
        return new ResponseVO<>(200, "操作成功", data);
    }

    /**
     * 成功响应 - 自定义消息
     */
    public static <T> ResponseVO<T> success(String message, T data) {
        return new ResponseVO<>(200, message, data);
    }

    /**
     * 错误响应
     */
    public static <T> ResponseVO<T> error(Integer code, String message) {
        return new ResponseVO<>(code, message, null);
    }

    /**
     * 错误响应 - 默认500
     */
    public static <T> ResponseVO<T> error(String message) {
        return new ResponseVO<>(500, message, null);
    }

    /**
     * 参数错误
     */
    public static <T> ResponseVO<T> badRequest(String message) {
        return new ResponseVO<>(400, message, null);
    }

    /**
     * 未授权
     */
    public static <T> ResponseVO<T> unauthorized(String message) {
        return new ResponseVO<>(401, message, null);
    }

    /**
     * 权限不足
     */
    public static <T> ResponseVO<T> forbidden(String message) {
        return new ResponseVO<>(403, message, null);
    }

    /**
     * 资源不存在
     */
    public static <T> ResponseVO<T> notFound(String message) {
        return new ResponseVO<>(404, message, null);
    }

    /**
     * 并发冲突响应（默认可重试）
     *
     * <p>返回 HTTP 200 + 业务码 409，与评分接口既有“HTTP 200 + 业务码”的错误返回风格保持一致；
     * 调用方可通过 {@code code=409} 与 {@code retryable} 判断是否重试。</p>
     */
    public static <T> ResponseVO<T> conflict(String message) {
        return conflict(message, true);
    }

    /**
     * 并发冲突响应
     *
     * @param retryable 同一请求是否可以安全重试
     */
    public static <T> ResponseVO<T> conflict(String message, boolean retryable) {
        ResponseVO<T> response = new ResponseVO<>(409, message, null);
        response.setRetryable(retryable);
        return response;
    }
}
