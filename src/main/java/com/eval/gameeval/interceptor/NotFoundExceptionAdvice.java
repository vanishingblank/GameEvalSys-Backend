package com.eval.gameeval.interceptor;

import com.eval.gameeval.models.VO.ResponseVO;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 统一已认证请求访问未知路由时的 404 响应体。
 * <p>
 * 未认证请求由 {@link RestAuthenticationEntryPoint} 直接返回 404；已认证请求进入 MVC 后，
 * Spring Boot 3.2 的静态资源处理器会抛出 {@link NoResourceFoundException}，默认响应体
 * 为空或为 Boot 默认错误结构。这里统一为 {@code ResponseVO} 的 404 结构，并标记
 * {@code X-Error-Written} 避免 {@link NotFoundFilter} 重复写入。
 */
@RestControllerAdvice
public class NotFoundExceptionAdvice {

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ResponseVO<Void>> handleNoResourceFound(
            NoResourceFoundException exception,
            HttpServletResponse response
    ) {
        response.setHeader("X-Error-Written", "1");
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ResponseVO.notFound("资源不存在"));
    }
}
