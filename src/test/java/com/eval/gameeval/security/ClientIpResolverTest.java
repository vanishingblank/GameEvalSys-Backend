package com.eval.gameeval.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 客户端真实 IP 解析与代理信任边界单元测试。
 */
@DisplayName("ClientIpResolver 代理信任边界测试")
class ClientIpResolverTest {

    private static final String DEFAULT_PROXIES = ClientIpResolver.DEFAULT_TRUSTED_PROXIES;

    private MockHttpServletRequest request(String remoteAddr, String forwardedFor, String realIp) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remoteAddr);
        if (forwardedFor != null) {
            request.addHeader("X-Forwarded-For", forwardedFor);
        }
        if (realIp != null) {
            request.addHeader("X-Real-IP", realIp);
        }
        return request;
    }

    @Test
    @DisplayName("非可信直连客户端：忽略伪造的 X-Forwarded-For / X-Real-IP")
    void untrustedRemoteIgnoresForwardedHeaders() {
        ClientIpResolver resolver = new ClientIpResolver(DEFAULT_PROXIES);
        String resolved = resolver.resolve(request("203.0.113.10", "1.2.3.4", "5.6.7.8"));
        assertThat(resolved).isEqualTo("203.0.113.10");
    }

    @Test
    @DisplayName("可信代理：XFF 最右侧真实客户端优先于客户端伪造的左侧地址")
    void trustedProxyUsesRightmostUntrustedHop() {
        ClientIpResolver resolver = new ClientIpResolver(DEFAULT_PROXIES);
        // 客户端伪造 1.2.3.4，nginx 追加真实客户端 203.0.113.7
        assertThat(resolver.resolve(request("172.18.0.2", "1.2.3.4, 203.0.113.7", null)))
                .isEqualTo("203.0.113.7");
        // 多级可信代理：从右向左跳过可信代理
        assertThat(resolver.resolve(request("172.18.0.2", "203.0.113.7, 10.0.0.5", null)))
                .isEqualTo("203.0.113.7");
    }

    @Test
    @DisplayName("可信代理：支持 X-Real-IP、unknown 过滤与端口/IPv6 规范化")
    void trustedProxySupportsRealIpAndNormalization() {
        ClientIpResolver resolver = new ClientIpResolver(DEFAULT_PROXIES);

        assertThat(resolver.resolve(request("172.18.0.2", null, "203.0.113.8")))
                .isEqualTo("203.0.113.8");
        assertThat(resolver.resolve(request("172.18.0.2", "unknown, 203.0.113.9", null)))
                .isEqualTo("203.0.113.9");
        assertThat(resolver.resolve(request("172.18.0.2", "203.0.113.7:1234", null)))
                .isEqualTo("203.0.113.7");
        assertThat(resolver.resolve(request("172.18.0.2", "[2001:db8::2]:8080", null)))
                .isEqualTo("2001:db8::2");
        assertThat(resolver.resolve(request("::1", "2001:db8::1", null)))
                .isEqualTo("2001:db8::1");
    }

    @Test
    @DisplayName("可信代理：非法头部不触发 DNS 解析，回退到直连地址")
    void invalidHeadersFallBackToRemoteAddr() {
        ClientIpResolver resolver = new ClientIpResolver(DEFAULT_PROXIES);
        assertThat(resolver.resolve(request("172.18.0.2", "evil.example", null)))
                .isEqualTo("172.18.0.2");
        assertThat(resolver.resolve(request("172.18.0.2", "999.1.1.1", "unknown")))
                .isEqualTo("172.18.0.2");
        assertThat(resolver.resolve(request("172.18.0.2", null, "not-an-ip")))
                .isEqualTo("172.18.0.2");
    }

    @Test
    @DisplayName("可信代理列表可配置：空配置时忽略所有转发头；自定义网段生效")
    void trustedProxyListIsConfigurable() {
        ClientIpResolver trustNothing = new ClientIpResolver("");
        assertThat(trustNothing.resolve(request("127.0.0.1", "203.0.113.7", "203.0.113.8")))
                .isEqualTo("127.0.0.1");

        ClientIpResolver custom = new ClientIpResolver("203.0.113.0/24");
        assertThat(custom.resolve(request("203.0.113.10", "198.51.100.4", null)))
                .isEqualTo("198.51.100.4");
        assertThat(custom.resolve(request("198.51.100.10", "203.0.113.4", null)))
                .isEqualTo("198.51.100.10");
    }

    @Test
    @DisplayName("非法 trusted-proxies 配置快速失败")
    void invalidTrustedProxyConfigFailsFast() {
        assertThatThrownBy(() -> new ClientIpResolver("not-a-cidr"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("trusted-proxies");
    }

    @Test
    @DisplayName("normalizeIp 拒绝带端口/方括号之外的非法字面量")
    void normalizeRejectsInvalidLiterals() {
        assertThat(ClientIpResolver.normalizeIp(" 203.0.113.7 ")).isEqualTo("203.0.113.7");
        assertThat(ClientIpResolver.normalizeIp("203.0.113.7:443")).isEqualTo("203.0.113.7");
        assertThat(ClientIpResolver.normalizeIp("[::1]")).isEqualTo("::1");
        assertThat(ClientIpResolver.normalizeIp("unknown")).isNull();
        assertThat(ClientIpResolver.normalizeIp("example.com")).isNull();
        assertThat(ClientIpResolver.normalizeIp("256.1.1.1")).isNull();
        assertThat(ClientIpResolver.normalizeIp("1.2.3.4:99999")).isNull();
        assertThat(ClientIpResolver.normalizeIp("")).isNull();
    }
}
