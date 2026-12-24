package com.eval.gameeval.exception;

import com.eval.gameeval.models.VO.ErrorDetailVO;
import com.eval.gameeval.models.VO.FieldErrorVO;
import com.eval.gameeval.models.VO.ResponseVO;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final String CODE_VALIDATION = "VALIDATION_ERROR";
    private static final String CODE_JSON_PARSE = "JSON_PARSE_ERROR";
    private static final String CODE_TYPE_MISMATCH = "TYPE_MISMATCH";
    private static final String CODE_MISSING_PARAM = "MISSING_PARAM";
    private static final String CODE_MISSING_HEADER = "MISSING_HEADER";

    @ExceptionHandler(AiException.class)
    public ResponseEntity<ResponseVO<ErrorDetailVO>> handleAiException(AiException ex) {
        ErrorDetailVO detail = new ErrorDetailVO(ex.getErrorCode(), List.of());
        return ResponseEntity.status(ex.getStatus())
                .body(new ResponseVO<>(ex.getStatus(), ex.getMessage(), detail));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ResponseVO<ErrorDetailVO>> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex
    ) {
        List<FieldErrorVO> errors = toFieldErrors(ex.getBindingResult().getFieldErrors());
        String message = firstMessage(errors, "参数错误");
        return badRequest(message, CODE_VALIDATION, errors);
    }

    @ExceptionHandler(BindException.class)
    public ResponseEntity<ResponseVO<ErrorDetailVO>> handleBindException(BindException ex) {
        List<FieldErrorVO> errors = toFieldErrors(ex.getBindingResult().getFieldErrors());
        String message = firstMessage(errors, "参数错误");
        return badRequest(message, CODE_VALIDATION, errors);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ResponseVO<ErrorDetailVO>> handleConstraintViolation(
            ConstraintViolationException ex
    ) {
        List<FieldErrorVO> errors = ex.getConstraintViolations().stream()
                .map(this::toFieldError)
                .collect(Collectors.toList());
        String message = firstMessage(errors, "参数错误");
        return badRequest(message, CODE_VALIDATION, errors);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ResponseVO<ErrorDetailVO>> handleHttpMessageNotReadable(
            HttpMessageNotReadableException ex
    ) {
        return badRequest("请求体格式错误", CODE_JSON_PARSE, List.of());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ResponseVO<ErrorDetailVO>> handleMethodArgumentTypeMismatch(
            MethodArgumentTypeMismatchException ex
    ) {
        List<FieldErrorVO> errors = List.of(
                new FieldErrorVO(ex.getName(), "参数类型错误")
        );
        return badRequest("参数类型错误", CODE_TYPE_MISMATCH, errors);
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ResponseVO<ErrorDetailVO>> handleMissingServletRequestParameter(
            MissingServletRequestParameterException ex
    ) {
        List<FieldErrorVO> errors = List.of(
                new FieldErrorVO(ex.getParameterName(), "缺少请求参数")
        );
        return badRequest("缺少请求参数", CODE_MISSING_PARAM, errors);
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ResponseVO<ErrorDetailVO>> handleMissingRequestHeader(
            MissingRequestHeaderException ex
    ) {
        List<FieldErrorVO> errors = List.of(
                new FieldErrorVO(ex.getHeaderName(), "缺少请求头")
        );
        return badRequest("缺少请求头", CODE_MISSING_HEADER, errors);
    }

    /**
     * 业务异常：HTTP 200 + 业务码（400/401/403/404/409），与评分接口既有返回风格保持一致。
     */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ResponseVO<Void>> handleBusinessException(BusinessException ex) {
        ResponseVO<Void> body = new ResponseVO<>(ex.getCode(), ex.getMessage(), null);
        if (ex.getRetryable() != null) {
            body.setRetryable(ex.getRetryable());
        }
        return ResponseEntity.ok(body);
    }

    /**
     * 并发冲突（行锁等待超时、死锁、唯一约束冲突等）：HTTP 200 + code=409 + retryable=true。
     * 事务已回滚且评分提交为幂等 upsert，前端可安全重试。
     */
    @ExceptionHandler({ConcurrencyFailureException.class, QueryTimeoutException.class, DuplicateKeyException.class})
    public ResponseEntity<ResponseVO<Void>> handleConcurrencyConflict(Exception ex) {
        log.warn("数据写入发生并发冲突: {}", ex.getMessage());
        return ResponseEntity.ok(ResponseVO.<Void>conflict("数据正在被同时写入，请稍后重试", true));
    }

    /**
     * 数据完整性错误（非唯一约束冲突，如字段/外键约束）：不可通过重试解决，返回 500。
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ResponseVO<Void>> handleDataIntegrityViolation(DataIntegrityViolationException ex) {
        log.error("数据完整性约束失败", ex);
        return internalError("数据保存失败，请稍后重试", false);
    }

    /**
     * 其他数据库访问异常。
     */
    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ResponseVO<Void>> handleDataAccessException(DataAccessException ex) {
        log.error("数据库访问异常", ex);
        return internalError("数据保存失败，请稍后重试", false);
    }

    /**
     * 未预期的运行时异常：统一返回 ResponseVO，避免前端收到非统一结构的默认错误页。
     * 注意：Spring MVC 的 404/405/415 等异常属于受检 ServletException，不会被此处理器捕获。
     */
    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<ResponseVO<Void>> handleUnexpectedRuntimeException(RuntimeException ex) {
        log.error("未预期的运行时异常", ex);
        return internalError("服务器内部错误，请稍后重试", false);
    }

    private ResponseEntity<ResponseVO<Void>> internalError(String message, boolean retryable) {
        ResponseVO<Void> body = new ResponseVO<>(500, message, null);
        body.setRetryable(retryable);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(body);
    }

    private ResponseEntity<ResponseVO<ErrorDetailVO>> badRequest(
            String message,
            String errorCode,
            List<FieldErrorVO> errors
    ) {
        ErrorDetailVO detail = new ErrorDetailVO(errorCode, errors);
        return ResponseEntity.badRequest().body(new ResponseVO<>(400, message, detail));
    }

    private List<FieldErrorVO> toFieldErrors(List<FieldError> fieldErrors) {
        List<FieldErrorVO> errors = new ArrayList<>();
        for (FieldError fieldError : fieldErrors) {
            String message = Optional.ofNullable(fieldError.getDefaultMessage())
                    .filter(m -> !m.isBlank())
                    .orElse("参数错误");
            errors.add(new FieldErrorVO(fieldError.getField(), message));
        }
        return errors;
    }

    private FieldErrorVO toFieldError(ConstraintViolation<?> violation) {
        String field = violation.getPropertyPath() == null
                ? ""
                : violation.getPropertyPath().toString();
        String message = Optional.ofNullable(violation.getMessage())
                .filter(m -> !m.isBlank())
                .orElse("参数错误");
        return new FieldErrorVO(field, message);
    }

    private String firstMessage(List<FieldErrorVO> errors, String fallback) {
        return errors.stream()
                .map(FieldErrorVO::getMessage)
                .filter(message -> message != null && !message.isBlank())
                .findFirst()
                .orElse(fallback);
    }
}
