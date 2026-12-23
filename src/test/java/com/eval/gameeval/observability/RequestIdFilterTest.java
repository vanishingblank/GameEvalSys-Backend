package com.eval.gameeval.observability;

import com.eval.gameeval.interceptor.RequestIdFilter;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link RequestIdFilter} 单元测试（G06-B #35）。
 * <p>覆盖：合法沿用、非法/缺失生成 UUID、响应头回写、MDC 写入与清理、异常路径清理、边界长度与字符集。</p>
 */
@DisplayName("RequestIdFilter 单元测试")
class RequestIdFilterTest {

    private static final String UUID_REGEX = "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$";

    private final RequestIdFilter filter = new RequestIdFilter();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    @DisplayName("合法 X-Request-Id：沿用客户端值，写入 MDC/请求属性/响应头，并在请求结束后清理 MDC")
    void validRequestIdIsReusedEchoedAndCleanedUp() throws Exception {
        String inbound = "client-abc_123.XYZ";
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/observability/probe");
        request.addHeader(RequestIdFilter.HEADER_NAME, inbound);
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicReference<String> mdcDuringChain = new AtomicReference<>();
        AtomicReference<String> attributeDuringChain = new AtomicReference<>();
        AtomicReference<String> headerDuringChain = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> {
            mdcDuringChain.set(MDC.get(RequestIdFilter.MDC_KEY));
            attributeDuringChain.set((String) req.getAttribute(RequestIdFilter.REQUEST_ATTRIBUTE));
            headerDuringChain.set(((MockHttpServletResponse) res).getHeader(RequestIdFilter.HEADER_NAME));
        });

        assertThat(mdcDuringChain.get()).isEqualTo(inbound);
        assertThat(attributeDuringChain.get()).isEqualTo(inbound);
        // 响应头必须在进入后续过滤链前就已写入，错误响应（401/403/404/500）才能带回该头
        assertThat(headerDuringChain.get()).isEqualTo(inbound);
        assertThat(response.getHeader(RequestIdFilter.HEADER_NAME)).isEqualTo(inbound);
        assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isNull();
    }

    @Test
    @DisplayName("缺失 X-Request-Id：生成 UUID 并回写响应头，MDC 请求结束后为空")
    void missingRequestIdGeneratesUuid() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/observability/probe");
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicReference<String> mdcDuringChain = new AtomicReference<>();
        filter.doFilter(request, response, (req, res) -> mdcDuringChain.set(MDC.get(RequestIdFilter.MDC_KEY)));

        String generated = response.getHeader(RequestIdFilter.HEADER_NAME);
        assertThat(generated).matches(UUID_REGEX);
        assertThat(UUID.fromString(generated)).hasToString(generated);
        assertThat(mdcDuringChain.get()).isEqualTo(generated);
        assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isNull();
    }

    @Test
    @DisplayName("非法 X-Request-Id：不沿用客户端值，改写为 UUID；连续请求生成的 ID 不同")
    void unsafeRequestIdIsReplacedWithFreshUuid() throws Exception {
        MockHttpServletRequest first = new MockHttpServletRequest("GET", "/observability/probe");
        first.addHeader(RequestIdFilter.HEADER_NAME, "bad id!");
        MockHttpServletResponse firstResponse = new MockHttpServletResponse();
        filter.doFilter(first, firstResponse, (req, res) -> {
        });

        MockHttpServletRequest second = new MockHttpServletRequest("GET", "/observability/probe");
        second.addHeader(RequestIdFilter.HEADER_NAME, "bad id!");
        MockHttpServletResponse secondResponse = new MockHttpServletResponse();
        filter.doFilter(second, secondResponse, (req, res) -> {
        });

        String firstGenerated = firstResponse.getHeader(RequestIdFilter.HEADER_NAME);
        String secondGenerated = secondResponse.getHeader(RequestIdFilter.HEADER_NAME);
        assertThat(firstGenerated).matches(UUID_REGEX).isNotEqualTo("bad id!");
        assertThat(secondGenerated).matches(UUID_REGEX).isNotEqualTo(firstGenerated);
    }

    @ParameterizedTest(name = "非法值 [{0}] 被替换为 UUID")
    @ValueSource(strings = {
            "",
            "   ",
            "short",
            "1234567",
            "abcd efgh",
            "abcd/efgh",
            "abcd$efgh",
            "abcd:efgh",
            "abcd;efgh",
            "abcd\tefgh",
            "abcd\r\nefgh",
            "<script>alert(1)</script>",
            "{\"requestId\":\"x\"}",
            "请求标识abcdef",
            "valid_id;drop"
    })
    @DisplayName("非法字符集/过短值：拒绝沿用并生成 UUID")
    void invalidRequestIdsAreRejected(String inbound) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/observability/probe");
        request.addHeader(RequestIdFilter.HEADER_NAME, inbound);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
            assertThat(MDC.get(RequestIdFilter.MDC_KEY))
                    .isNotNull()
                    .matches(UUID_REGEX);
        });

        assertThat(response.getHeader(RequestIdFilter.HEADER_NAME))
                .isNotNull()
                .matches(UUID_REGEX)
                .isNotEqualTo(inbound);
        assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isNull();
    }

    @ParameterizedTest(name = "合法边界值 [{0}] 被沿用")
    @MethodSource("validRequestIds")
    @DisplayName("安全字符集与 8/64 位边界内的值：沿用客户端值")
    void validBoundaryRequestIdsAreReused(String inbound) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/observability/probe");
        request.addHeader(RequestIdFilter.HEADER_NAME, inbound);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isEqualTo(inbound));

        assertThat(response.getHeader(RequestIdFilter.HEADER_NAME)).isEqualTo(inbound);
        assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isNull();
    }

    @Test
    @DisplayName("长度超过 64 的 X-Request-Id 被拒绝并替换为 UUID")
    void overlongRequestIdIsRejected() throws Exception {
        String overlong = "a".repeat(65);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/observability/probe");
        request.addHeader(RequestIdFilter.HEADER_NAME, overlong);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
        });

        assertThat(response.getHeader(RequestIdFilter.HEADER_NAME))
                .matches(UUID_REGEX)
                .isNotEqualTo(overlong);
    }

    @Test
    @DisplayName("后续过滤链抛异常时：MDC 仍被清理，且错误响应已带有 X-Request-Id")
    void mdcIsCleanedUpWhenChainThrows() {
        String inbound = "client-exception-0001";
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/observability/probe");
        request.addHeader(RequestIdFilter.HEADER_NAME, inbound);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThatThrownBy(() -> filter.doFilter(request, response, (req, res) -> {
            assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isEqualTo(inbound);
            throw new ServletException("simulated downstream failure");
        })).isInstanceOf(ServletException.class);

        assertThat(response.getHeader(RequestIdFilter.HEADER_NAME)).isEqualTo(inbound);
        assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isNull();
    }

    @Test
    @DisplayName("只清理自身的 MDC key，不误删其他组件写入的 MDC 字段")
    void filterOnlyRemovesItsOwnMdcKey() throws Exception {
        MDC.put("otherComponent", "keep-me");
        try {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/observability/probe");
            request.addHeader(RequestIdFilter.HEADER_NAME, "client-mdc-0001");
            MockHttpServletResponse response = new MockHttpServletResponse();

            filter.doFilter(request, response, (req, res) -> {
                assertThat(MDC.get("otherComponent")).isEqualTo("keep-me");
                assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isEqualTo("client-mdc-0001");
            });

            assertThat(MDC.get("otherComponent")).isEqualTo("keep-me");
            assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isNull();
        } finally {
            MDC.remove("otherComponent");
        }
    }

    @Test
    @DisplayName("resolveRequestId：null/空白返回 UUID，合法值原样返回，非法值返回 UUID")
    void resolveRequestIdContract() {
        assertThat(RequestIdFilter.resolveRequestId("req-12345678")).isEqualTo("req-12345678");
        assertThat(RequestIdFilter.resolveRequestId(null)).matches(UUID_REGEX);
        assertThat(RequestIdFilter.resolveRequestId("")).matches(UUID_REGEX);
        assertThat(RequestIdFilter.resolveRequestId("bad/id")).matches(UUID_REGEX);
        assertThat(RequestIdFilter.currentRequestId()).isNull();
    }

    static Stream<String> validRequestIds() {
        return Stream.of(
                "12345678",
                "client-abc_123.XYZ",
                "req.2026-12-23_0102",
                "A".repeat(64),
                "9".repeat(64)
        );
    }

    @Test
    @DisplayName("合法值列表覆盖点、下划线、连字符与数字组合")
    void validRequestIdsCoverAllowedChars() {
        List<String> ids = validRequestIds().toList();
        assertThat(ids).allSatisfy(id -> assertThat(RequestIdFilter.resolveRequestId(id)).isEqualTo(id));
    }
}
