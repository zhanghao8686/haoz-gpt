package com.haozgpt.security.core;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

public class PublicHttpTargetPolicy {

    private final Set<String> deploymentAllowedHosts;
    private final HostResolver hostResolver;

    /**
     * 使用部署白名单和域名解析器创建公网 HTTP 目标策略。
     *
     * @param deploymentAllowedHosts 部署允许主机
     * @param hostResolver 域名解析器
     */
    public PublicHttpTargetPolicy(
            Set<String> deploymentAllowedHosts,
            HostResolver hostResolver) {
        this.deploymentAllowedHosts =
                normalizeHosts(deploymentAllowedHosts);
        this.hostResolver = hostResolver;
    }

    /**
     * 校验目标协议、两层主机白名单和 DNS 解析结果。
     *
     * @param targetUri 目标地址
     * @param resourceAllowedHosts 当前资源允许主机
     */
    public void validate(
            URI targetUri,
            Set<String> resourceAllowedHosts) {
        if (targetUri == null
                || targetUri.getScheme() == null
                || targetUri.getHost() == null
                || targetUri.getUserInfo() != null
                || !Set.of("http", "https").contains(
                        targetUri.getScheme().toLowerCase(Locale.ROOT))) {
            throw rejected("目标必须是有效的 HTTP 或 HTTPS 地址");
        }
        String host = normalizeHost(targetUri.getHost());
        if (!deploymentAllowedHosts.contains(host)) {
            throw rejected("目标主机未被部署允许");
        }
        if (!normalizeHosts(resourceAllowedHosts).contains(host)) {
            throw rejected("目标主机未被当前配置允许");
        }
        InetAddress[] addresses;
        try {
            addresses = hostResolver.resolve(host);
        } catch (UnknownHostException exception) {
            throw rejected("目标主机无法解析");
        }
        if (addresses.length == 0
                || Arrays.stream(addresses)
                        .anyMatch(PublicHttpTargetPolicy::isBlockedAddress)) {
            throw rejected("目标地址不允许访问");
        }
    }

    /**
     * 解析逗号分隔的部署主机配置。
     *
     * @param allowedHosts 主机配置
     * @return 规范化主机
     */
    public static Set<String> parseHosts(String allowedHosts) {
        if (allowedHosts == null || allowedHosts.isBlank()) {
            return Set.of();
        }
        return normalizeHosts(Set.of(allowedHosts.split(",")));
    }

    /**
     * 判断地址是否属于内网、环回、链路本地或其他非公开范围。
     *
     * @param address DNS 解析地址
     * @return 是否应拒绝
     */
    private static boolean isBlockedAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        if (address instanceof Inet6Address) {
            byte first = address.getAddress()[0];
            return (first & 0xFE) == 0xFC;
        }
        byte[] bytes = address.getAddress();
        int first = Byte.toUnsignedInt(bytes[0]);
        int second = Byte.toUnsignedInt(bytes[1]);
        return first == 0
                || first >= 224
                || (first == 100 && second >= 64 && second <= 127);
    }

    /**
     * 规范化一组主机名。
     *
     * @param hosts 主机名
     * @return 不重复的小写主机名
     */
    private static Set<String> normalizeHosts(Set<String> hosts) {
        if (hosts == null || hosts.isEmpty()) {
            return Set.of();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String host : hosts) {
            if (host != null && !host.isBlank()) {
                normalized.add(normalizeHost(host));
            }
        }
        return Set.copyOf(normalized);
    }

    /**
     * 去除主机首尾空白并转为小写。
     *
     * @param host 主机名
     * @return 规范化主机名
     */
    private static String normalizeHost(String host) {
        return host.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 创建不包含目标细节的拒绝异常。
     *
     * @param detail 拒绝原因
     * @return 目标拒绝异常
     */
    private static TargetRejectedException rejected(String detail) {
        return new TargetRejectedException(detail);
    }

    public static class TargetRejectedException
            extends RuntimeException {

        /**
         * 创建目标拒绝异常。
         *
         * @param message 拒绝原因
         */
        public TargetRejectedException(String message) {
            super(message);
        }
    }

    @FunctionalInterface
    public interface HostResolver {

        /**
         * 解析主机的全部地址。
         *
         * @param host 主机名
         * @return 解析地址
         * @throws UnknownHostException 主机无法解析
         */
        InetAddress[] resolve(String host) throws UnknownHostException;
    }
}
