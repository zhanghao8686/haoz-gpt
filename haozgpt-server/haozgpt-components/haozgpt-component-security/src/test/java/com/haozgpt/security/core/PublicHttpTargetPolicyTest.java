package com.haozgpt.security.core;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.URI;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PublicHttpTargetPolicyTest {

    /**
     * 验证目标必须同时命中部署白名单和调用方白名单。
     */
    @Test
    void rejectsHostOutsideAllowLists() {
        PublicHttpTargetPolicy policy = new PublicHttpTargetPolicy(
                Set.of("api.example.com"),
                host -> new InetAddress[] {
                    InetAddress.getByName("8.8.8.8")
                });

        assertThatThrownBy(() -> policy.validate(
                        URI.create("https://other.example.com/events"),
                        Set.of("other.example.com")))
                .isInstanceOf(PublicHttpTargetPolicy.TargetRejectedException.class)
                .hasMessageContaining("目标主机未被部署允许");
    }

    /**
     * 验证域名解析到私网或环回地址时仍会被拒绝。
     */
    @Test
    void rejectsPrivateAddressesAfterDnsResolution() {
        for (String address : Set.of(
                "10.1.2.3",
                "127.0.0.1",
                "169.254.1.2",
                "fc00::1")) {
            PublicHttpTargetPolicy policy = new PublicHttpTargetPolicy(
                    Set.of("api.example.com"),
                    host -> new InetAddress[] {
                        InetAddress.getByName(address)
                    });

            assertThatThrownBy(() -> policy.validate(
                            URI.create("https://api.example.com/events"),
                            Set.of("api.example.com")))
                    .isInstanceOf(
                            PublicHttpTargetPolicy.TargetRejectedException.class)
                    .hasMessageContaining("目标地址不允许访问");
        }
    }

    /**
     * 验证公开地址且两层白名单都匹配时允许访问。
     */
    @Test
    void acceptsPublicAddressInBothAllowLists() {
        PublicHttpTargetPolicy policy = new PublicHttpTargetPolicy(
                Set.of("api.example.com"),
                host -> new InetAddress[] {
                    InetAddress.getByName("8.8.8.8")
                });

        assertThatCode(() -> policy.validate(
                        URI.create("https://api.example.com/events"),
                        Set.of("api.example.com")))
                .doesNotThrowAnyException();
    }
}
