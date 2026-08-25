package com.haozgpt.module.agent.controller;

import com.haozgpt.module.agent.protocol.ChannelProtocolAdapter.ChannelProtocolRequest;
import com.haozgpt.module.agent.service.ChannelCallbackService;
import com.haozgpt.web.error.HaozGptProblemException;
import com.haozgpt.web.filter.HaozGptRequestIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "官方渠道回调")
@RestController
public class ChannelCallbackController {

    private static final int MAX_BODY_CHARACTERS = 1_000_000;

    private final ChannelCallbackService service;

    /**
     * 创建官方渠道回调接口。
     *
     * @param service 回调服务
     */
    public ChannelCallbackController(ChannelCallbackService service) {
        this.service = service;
    }

    /**
     * 处理官方平台首次绑定挑战。
     *
     * @param channelKey 渠道标识
     * @param queryParameters 查询参数
     * @param headers 请求头
     * @return 挑战响应
     */
    @Operation(summary = "校验官方渠道回调地址")
    @GetMapping(
            value = "/api/callback/v1/channels/{channelKey}",
            produces = MediaType.TEXT_PLAIN_VALUE)
    public String verifyChallenge(
            @PathVariable("channelKey") String channelKey,
            @RequestParam Map<String, String> queryParameters,
            @RequestHeader Map<String, String> headers) {
        return service.verifyChallenge(
                channelKey,
                protocolRequest(queryParameters, headers, ""));
    }

    /**
     * 接收一条官方渠道消息。
     *
     * @param channelKey 渠道标识
     * @param queryParameters 查询参数
     * @param headers 请求头
     * @param body 原始正文
     * @param requestId 请求标识
     * @param servletRequest HTTP 请求
     * @return 协议立即响应
     */
    @Operation(summary = "接收官方渠道消息")
    @PostMapping(
            value = "/api/callback/v1/channels/{channelKey}",
            produces = MediaType.TEXT_PLAIN_VALUE)
    public String receive(
            @PathVariable("channelKey") String channelKey,
            @RequestParam Map<String, String> queryParameters,
            @RequestHeader Map<String, String> headers,
            @RequestBody(required = false) String body,
            @RequestHeader(
                    name = HaozGptRequestIdFilter.REQUEST_ID_HEADER,
                    required = false) String requestId,
            HttpServletRequest servletRequest) {
        String normalizedBody = body == null ? "" : body;
        if (normalizedBody.length() > MAX_BODY_CHARACTERS) {
            throw new HaozGptProblemException(
                    HttpStatus.PAYLOAD_TOO_LARGE,
                    "channel-callback-body-too-large",
                    "官方回调正文过大",
                    "官方回调正文不能超过 1000000 个字符");
        }
        return service.handleMessage(
                        channelKey,
                        protocolRequest(
                                queryParameters,
                                headers,
                                normalizedBody),
                        HaozGptRequestIdFilter.currentRequestId(requestId),
                        servletRequest.getRemoteAddr())
                .acknowledgment();
    }

    /**
     * 创建不依赖 Servlet 的协议请求。
     *
     * @param queryParameters 查询参数
     * @param headers 请求头
     * @param body 原始正文
     * @return 协议请求
     */
    private ChannelProtocolRequest protocolRequest(
            Map<String, String> queryParameters,
            Map<String, String> headers,
            String body) {
        Map<String, String> normalizedHeaders = new LinkedHashMap<>();
        headers.forEach((name, value) -> normalizedHeaders.put(
                name.toLowerCase(Locale.ROOT),
                value));
        return new ChannelProtocolRequest(
                Map.copyOf(queryParameters),
                Map.copyOf(normalizedHeaders),
                body,
                Instant.now());
    }
}
