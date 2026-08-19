package com.haozgpt.module.agent.tool;

import com.haozgpt.web.error.HaozGptProblemException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class HttpToolTargetPolicy {

    private final Set<String> deploymentAllowedHosts;
    private final HostResolver hostResolver;

    /**
     * 使用部署配置创建 HTTP 工具目标策略。
     *
     * @param allowedHosts 逗号分隔的部署允许主机
     */
    @Autowired
    public HttpToolTargetPolicy(
            @Value("${haozgpt.agent.http-tool.allowed-hosts:}") String allowedHosts) {
        this(parseHosts(allowedHosts), InetAddress::getAllByName);
    }

    /**
     * 使用明确主机和解析器创建可测试的目标策略。
     *
     * @param deploymentAllowedHosts 部署允许主机
     * @param hostResolver 域名解析器
     */
    public HttpToolTargetPolicy(
            Set<String> deploymentAllowedHosts,
            HostResolver hostResolver) {
        this.deploymentAllowedHosts = normalizeHosts(deploymentAllowedHosts);
        this.hostResolver = hostResolver;
    }

    /**
     * 校验目标协议、主机白名单和 DNS 解析后的地址。
     *
     * @param targetUri 目标地址
     * @param toolAllowedHosts 工具自身允许主机
     */
    public void validate(URI targetUri, Set<String> toolAllowedHosts) {
        if (targetUri == null
                || targetUri.getScheme() == null
                || targetUri.getHost() == null
                || targetUri.getUserInfo() != null
                || !Set.of("http", "https").contains(targetUri.getScheme().toLowerCase(Locale.ROOT))) {
            throw targetRejected("HTTP 工具目标必须是有效的 HTTP 或 HTTPS 地址");
        }
        String host = normalizeHost(targetUri.getHost());
        if (!deploymentAllowedHosts.contains(host)) {
            throw targetRejected("目标主机未被部署允许");
        }
        if (!normalizeHosts(toolAllowedHosts).contains(host)) {
            throw targetRejected("目标主机未被当前工具允许");
        }
        InetAddress[] addresses;
        try {
            addresses = hostResolver.resolve(host);
        } catch (UnknownHostException exception) {
            throw targetRejected("目标主机无法解析");
        }
        if (addresses.length == 0 || Arrays.stream(addresses).anyMatch(this::isBlockedAddress)) {
            throw targetRejected("目标地址不允许访问");
        }
    }

    /**
     * 判断地址是否属于内网、环回、链路本地或其他非公开范围。
     *
     * @param address DNS 解析地址
     * @return 是否应拒绝
     */
    private boolean isBlockedAddress(InetAddress address) {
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
     * 解析逗号分隔的主机配置。
     *
     * @param allowedHosts 配置文本
     * @return 规范化主机
     */
    private static Set<String> parseHosts(String allowedHosts) {
        if (allowedHosts == null || allowedHosts.isBlank()) {
            return Set.of();
        }
        return normalizeHosts(Set.of(allowedHosts.split(",")));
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
     * 创建稳定且不泄露目标细节的拒绝错误。
     *
     * @param detail 错误说明
     * @return 目标拒绝错误
     */
    private HaozGptProblemException targetRejected(String detail) {
        return new HaozGptProblemException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "http-tool-target-rejected",
                "HTTP 工具目标被拒绝",
                detail);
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
