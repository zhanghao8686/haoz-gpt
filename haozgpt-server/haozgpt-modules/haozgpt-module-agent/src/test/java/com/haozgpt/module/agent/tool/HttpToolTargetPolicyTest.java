package com.haozgpt.module.agent.tool;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haozgpt.web.error.HaozGptProblemException;
import java.net.InetAddress;
import java.net.URI;
import java.util.Set;
import org.junit.jupiter.api.Test;

class HttpToolTargetPolicyTest {

    /**
     * 验证目标主机必须同时出现在部署白名单和工具白名单。
     */
    @Test
    void rejectsHostOutsideAllowLists() {
        HttpToolTargetPolicy policy = new HttpToolTargetPolicy(
                Set.of("api.example.com"),
                host -> new InetAddress[] {InetAddress.getByName("8.8.8.8")});

        assertThatThrownBy(() -> policy.validate(
                        URI.create("https://other.example.com/data"),
                        Set.of("other.example.com")))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessageContaining("目标主机未被部署允许");
    }

    /**
     * 验证允许域名解析到私网、环回或链路本地地址后仍会被拒绝。
     */
    @Test
    void rejectsPrivateAddressesAfterDnsResolution() {
        for (String address : Set.of("10.1.2.3", "127.0.0.1", "169.254.1.2", "fc00::1")) {
            HttpToolTargetPolicy policy = new HttpToolTargetPolicy(
                    Set.of("api.example.com"),
                    host -> new InetAddress[] {InetAddress.getByName(address)});

            assertThatThrownBy(() -> policy.validate(
                            URI.create("https://api.example.com/data"),
                            Set.of("api.example.com")))
                    .isInstanceOf(HaozGptProblemException.class)
                    .hasMessageContaining("目标地址不允许访问");
        }
    }

    /**
     * 验证公开地址且主机白名单匹配时可以继续执行。
     */
    @Test
    void acceptsPublicAddressInBothAllowLists() {
        HttpToolTargetPolicy policy = new HttpToolTargetPolicy(
                Set.of("api.example.com"),
                host -> new InetAddress[] {InetAddress.getByName("8.8.8.8")});

        assertThatCode(() -> policy.validate(
                        URI.create("https://api.example.com/data"),
                        Set.of("api.example.com")))
                .doesNotThrowAnyException();
    }
}
