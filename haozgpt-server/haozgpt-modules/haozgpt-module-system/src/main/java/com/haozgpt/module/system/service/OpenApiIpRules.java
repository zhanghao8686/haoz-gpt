package com.haozgpt.module.system.service;

import java.net.InetAddress;
import java.util.regex.Pattern;

final class OpenApiIpRules {

    private static final Pattern IPV4_PATTERN =
            Pattern.compile("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}");
    private static final Pattern IPV6_PATTERN =
            Pattern.compile("[0-9A-Fa-f:]+");

    private OpenApiIpRules() {
    }

    /**
     * 校验并规范化精确 IP 或 CIDR 规则。
     *
     * @param rule 原始规则
     * @return 规范化规则
     */
    static String normalize(String rule) {
        try {
            if (rule == null || rule.isBlank()) {
                throw new IllegalArgumentException();
            }
            String[] parts = rule.trim().split("/", 2);
            if (!isLiteral(parts[0])) {
                throw new IllegalArgumentException();
            }
            InetAddress address = InetAddress.getByName(parts[0]);
            validateIpv4Octets(parts[0], address.getAddress().length);
            int maximumPrefix = address.getAddress().length * 8;
            int prefix = parts.length == 1
                    ? maximumPrefix
                    : Integer.parseInt(parts[1]);
            if (prefix < 0 || prefix > maximumPrefix) {
                throw new IllegalArgumentException();
            }
            return address.getHostAddress()
                    + (parts.length == 1 ? "" : "/" + prefix);
        } catch (Exception exception) {
            throw new IllegalArgumentException("IP 白名单必须是精确 IP 或 CIDR", exception);
        }
    }

    /**
     * 判断客户端 IP 是否命中白名单规则。
     *
     * @param clientIp 客户端 IP
     * @param rule 白名单规则
     * @return 是否命中
     */
    static boolean matches(String clientIp, String rule) {
        try {
            if (!isLiteral(clientIp)) {
                return false;
            }
            String normalizedRule = normalize(rule);
            String[] parts = normalizedRule.split("/", 2);
            byte[] address = InetAddress.getByName(clientIp).getAddress();
            byte[] network = InetAddress.getByName(parts[0]).getAddress();
            if (address.length != network.length) {
                return false;
            }
            int prefix = parts.length == 1
                    ? address.length * 8
                    : Integer.parseInt(parts[1]);
            for (int index = 0; index < address.length; index++) {
                int remaining = prefix - index * 8;
                int mask = remaining >= 8
                        ? 0xFF
                        : remaining <= 0 ? 0 : 0xFF << (8 - remaining);
                if ((address[index] & mask) != (network[index] & mask)) {
                    return false;
                }
            }
            return true;
        } catch (Exception exception) {
            return false;
        }
    }

    /**
     * 判断文本是否为 IP 字面量，避免白名单校验触发 DNS。
     *
     * @param value 地址文本
     * @return 是否为 IP 字面量
     */
    private static boolean isLiteral(String value) {
        return value != null
                && (IPV4_PATTERN.matcher(value).matches()
                || IPV6_PATTERN.matcher(value).matches());
    }

    /**
     * 阻止 IPv4 八位组越界。
     *
     * @param value IPv4 文本
     * @param addressLength 解析后的地址长度
     */
    private static void validateIpv4Octets(
            String value,
            int addressLength) {
        if (addressLength != 4) {
            return;
        }
        for (String part : value.split("\\.")) {
            if (Integer.parseInt(part) > 255) {
                throw new IllegalArgumentException();
            }
        }
    }
}
