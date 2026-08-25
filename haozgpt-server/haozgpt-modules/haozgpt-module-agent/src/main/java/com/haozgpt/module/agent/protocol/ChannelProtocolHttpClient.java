package com.haozgpt.module.agent.protocol;

import com.haozgpt.module.agent.tool.HttpToolTargetPolicy;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class ChannelProtocolHttpClient {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);

    private final HttpToolTargetPolicy targetPolicy;

    /**
     * 创建受 SSRF 策略保护的渠道 HTTP 客户端。
     *
     * @param targetPolicy 目标主机策略
     */
    public ChannelProtocolHttpClient(HttpToolTargetPolicy targetPolicy) {
        this.targetPolicy = targetPolicy;
    }

    /**
     * 发送 JSON 回复且不读取供应商响应正文。
     *
     * @param targetUri 目标地址
     * @param allowedHosts 渠道配置允许主机
     * @param headers 请求头
     * @param body JSON 正文
     * @return HTTP 状态码
     */
    public int postJson(
            URI targetUri,
            Set<String> allowedHosts,
            Map<String, String> headers,
            String body) {
        targetPolicy.validate(targetUri, allowedHosts);
        HttpRequest.Builder builder = HttpRequest.newBuilder(targetUri)
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        body,
                        StandardCharsets.UTF_8));
        headers.forEach(builder::header);
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        try {
            return client.send(
                            builder.build(),
                            HttpResponse.BodyHandlers.discarding())
                    .statusCode();
        } catch (java.net.http.HttpTimeoutException exception) {
            throw new ChannelProtocolException(
                    "channel-reply-timeout",
                    "官方渠道回复请求超时",
                    null,
                    true);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ChannelProtocolException(
                    "channel-reply-interrupted",
                    "官方渠道回复请求被中断",
                    null,
                    true);
        } catch (IOException exception) {
            throw new ChannelProtocolException(
                    "channel-reply-unavailable",
                    "官方渠道回复请求失败",
                    null,
                    true);
        }
    }
}
