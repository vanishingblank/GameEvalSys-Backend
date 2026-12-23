package com.eval.gameeval.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 解析客户端真实 IP，限制代理转发头的信任边界。
 * <p>
 * 仅当直连对端（{@code request.getRemoteAddr()}）属于受信任代理网段时才读取
 * {@code X-Forwarded-For}/{@code X-Real-IP}。对于 {@code X-Forwarded-For}，
 * 从右向左跳过受信任代理，返回第一个非受信任地址，避免客户端在请求头左侧
 * 伪造地址（nginx 的 {@code $proxy_add_x_forwarded_for} 会把真实对端追加到右侧）。
 * <p>
 * 默认信任回环与私有网段，适配 Docker / LXC 反向代理拓扑；如果后端可能被不可信
 * 内网客户端直达，应通过 {@code app.security.trusted-proxies} 收窄为仅代理地址。
 */
@Component
public class ClientIpResolver {

    public static final String DEFAULT_TRUSTED_PROXIES =
            "127.0.0.0/8,::1/128,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16";

    private static final String HEADER_FORWARDED_FOR = "X-Forwarded-For";
    private static final String HEADER_REAL_IP = "X-Real-IP";

    private final List<IpAddressMatcher> trustedProxyMatchers;

    public ClientIpResolver(
            @Value("${app.security.trusted-proxies:" + DEFAULT_TRUSTED_PROXIES + "}") String trustedProxies) {
        this.trustedProxyMatchers = buildMatchers(trustedProxies);
    }

    /**
     * 解析客户端 IP。无法确定时返回直连对端地址。
     */
    public String resolve(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String remoteAddr = normalizeIp(request.getRemoteAddr());
        if (remoteAddr == null) {
            return null;
        }
        if (!isTrustedProxy(remoteAddr)) {
            return remoteAddr;
        }

        List<String> forwardedChain = parseForwardedChain(request.getHeader(HEADER_FORWARDED_FOR));
        if (!forwardedChain.isEmpty()) {
            for (int i = forwardedChain.size() - 1; i >= 0; i--) {
                String candidate = forwardedChain.get(i);
                if (!isTrustedProxy(candidate)) {
                    return candidate;
                }
            }
            // 整条链路都是受信任代理时，最左端即发起方（可信网络内）。
            return forwardedChain.get(0);
        }

        String realIp = normalizeIp(request.getHeader(HEADER_REAL_IP));
        if (realIp != null) {
            return realIp;
        }
        return remoteAddr;
    }

    private boolean isTrustedProxy(String ip) {
        if (ip == null || trustedProxyMatchers.isEmpty()) {
            return false;
        }
        for (IpAddressMatcher matcher : trustedProxyMatchers) {
            try {
                if (matcher.matches(ip)) {
                    return true;
                }
            } catch (RuntimeException ignored) {
                // 非法地址不视为可信代理
            }
        }
        return false;
    }

    private static List<IpAddressMatcher> buildMatchers(String raw) {
        List<String> specs = parseSpecs(raw);
        if (specs.isEmpty()) {
            return Collections.emptyList();
        }
        List<IpAddressMatcher> matchers = new ArrayList<>(specs.size());
        for (String spec : specs) {
            try {
                matchers.add(new IpAddressMatcher(spec));
            } catch (RuntimeException e) {
                throw new IllegalArgumentException(
                        "Invalid app.security.trusted-proxies entry: " + spec + " (expected IP or CIDR)", e);
            }
        }
        return Collections.unmodifiableList(matchers);
    }

    private static List<String> parseSpecs(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<String> specs = new ArrayList<>();
        for (String part : raw.split(",")) {
            String candidate = part.trim();
            if (!candidate.isEmpty()) {
                specs.add(candidate);
            }
        }
        return specs;
    }

    private static List<String> parseForwardedChain(String headerValue) {
        if (headerValue == null || headerValue.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<String> chain = new ArrayList<>();
        for (String part : headerValue.split(",")) {
            String candidate = normalizeIp(part);
            if (candidate != null) {
                chain.add(candidate);
            }
        }
        return chain;
    }

    /**
     * 规范化地址：去除端口与 IPv6 方括号，过滤非法值与 unknown。
     */
    static String normalizeIp(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty() || "unknown".equalsIgnoreCase(value)) {
            return null;
        }
        // [IPv6]:port 或 [IPv6]
        if (value.startsWith("[")) {
            int closing = value.indexOf(']');
            if (closing <= 1) {
                return null;
            }
            String rest = value.substring(closing + 1);
            if (!rest.isEmpty() && !(rest.startsWith(":") && isPort(rest.substring(1)))) {
                return null;
            }
            value = value.substring(1, closing);
        } else {
            int firstColon = value.indexOf(':');
            int lastColon = value.lastIndexOf(':');
            if (firstColon > 0 && firstColon == lastColon) {
                // IPv4:port
                String host = value.substring(0, firstColon);
                String port = value.substring(firstColon + 1);
                if (isValidIpv4(host) && isPort(port)) {
                    value = host;
                }
            }
        }
        if (isValidIpv4(value) || isValidIpv6(value)) {
            return value;
        }
        return null;
    }

    private static boolean isPort(String value) {
        if (value == null || value.isEmpty() || value.length() > 5) {
            return false;
        }
        for (char c : value.toCharArray()) {
            if (!Character.isDigit(c)) {
                return false;
            }
        }
        int port = Integer.parseInt(value);
        return port > 0 && port <= 65535;
    }

    private static boolean isValidIpv4(String value) {
        if (value == null) {
            return false;
        }
        String[] parts = value.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) {
                return false;
            }
            if (part.length() > 1 && part.charAt(0) == '0') {
                return false;
            }
            for (char c : part.toCharArray()) {
                if (!Character.isDigit(c)) {
                    return false;
                }
            }
            if (Integer.parseInt(part) > 255) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidIpv6(String value) {
        if (value == null || value.length() > 45 || !value.contains(":")) {
            return false;
        }
        int colons = 0;
        for (char c : value.toCharArray()) {
            if (c == ':') {
                colons++;
            } else if (c == '.') {
                continue;
            } else if (Character.digit(c, 16) < 0) {
                return false;
            }
        }
        return colons >= 2;
    }
}
