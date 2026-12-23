package com.eval.gameeval.interceptor;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 请求 ID 过滤器（G06-B #35）。
 *
 * <p>契约：</p>
 * <ul>
 *   <li>读取请求头 {@value #HEADER_NAME}；仅当值匹配 {@code ^[A-Za-z0-9._-]{8,64}$} 时沿用，
 *       缺失或非法（含注入字符、超长、过短、空白等）时生成 UUID。</li>
 *   <li>将最终请求 ID 写入 SLF4J MDC（key 为 {@value #MDC_KEY}）与请求属性
 *       {@value #REQUEST_ATTRIBUTE}，并回写响应头 {@value #HEADER_NAME}，供前端/调用方与日志关联。</li>
 *   <li>以 {@link Ordered#HIGHEST_PRECEDENCE} 注册，先于 Spring Security 过滤链执行；
 *       因此 400/401/403/404/500 等错误响应同样携带 {@code X-Request-Id} 响应头。</li>
 *   <li>请求结束（含异常）时在 {@code finally} 中移除 MDC 键，避免 Servlet 线程复用造成串号；
 *       仅移除自身 key，不清理其他组件写入的 MDC。</li>
 * </ul>
 *
 * <p>该请求 ID 仅用于日志/响应关联，不参与认证、授权或业务判断；不改动响应体结构。</p>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestIdFilter extends OncePerRequestFilter {

    /** 请求/响应头名称。 */
    public static final String HEADER_NAME = "X-Request-Id";

    /** SLF4J MDC 键名，与 logback-spring.xml 中的 {@code %X{requestId:-}} 对应。 */
    public static final String MDC_KEY = "requestId";

    /** 请求属性键名，便于过滤器之后的组件读取本次请求 ID。 */
    public static final String REQUEST_ATTRIBUTE = RequestIdFilter.class.getName() + ".requestId";

    /**
     * 允许沿用的安全字符集：字母、数字、点、下划线、连字符；长度 8–64。
     * 限制字符集可避免日志换行注入/响应头注入，并保证可直接检索。
     */
    private static final Pattern SAFE_REQUEST_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{8,64}$");

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String requestId = resolveRequestId(request.getHeader(HEADER_NAME));
        request.setAttribute(REQUEST_ATTRIBUTE, requestId);
        MDC.put(MDC_KEY, requestId);
        // 在进入安全过滤链/业务处理前写入，保证任何错误响应（401/403/404/500）都能带回该头。
        response.setHeader(HEADER_NAME, requestId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            // 仅移除本过滤器写入的 key，避免污染其他 MDC 字段；也避免线程复用串号。
            MDC.remove(MDC_KEY);
        }
    }

    /**
     * 解析最终请求 ID：合法沿用，否则生成 UUID。
     *
     * @param inboundHeader 客户端传入的 {@value #HEADER_NAME}（可为 {@code null}）
     * @return 合法请求 ID
     */
    public static String resolveRequestId(String inboundHeader) {
        if (inboundHeader != null && SAFE_REQUEST_ID_PATTERN.matcher(inboundHeader).matches()) {
            return inboundHeader;
        }
        return UUID.randomUUID().toString();
    }

    /**
     * 当前线程 MDC 中的请求 ID；不在请求处理线程内时返回 {@code null}。
     */
    public static String currentRequestId() {
        return MDC.get(MDC_KEY);
    }
}
