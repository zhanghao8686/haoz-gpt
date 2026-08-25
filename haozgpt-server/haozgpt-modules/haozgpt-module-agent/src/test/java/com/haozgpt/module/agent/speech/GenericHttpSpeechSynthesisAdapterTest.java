package com.haozgpt.module.agent.speech;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.verify;

import com.haozgpt.module.agent.speech.SpeechSynthesisAdapter.SpeechSynthesisRequest;
import com.haozgpt.module.system.api.ExternalServiceRuntimeConfiguration;
import com.haozgpt.security.core.PublicHttpTargetPolicy;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import tools.jackson.databind.json.JsonMapper;

class GenericHttpSpeechSynthesisAdapterTest {

    private HttpServer server;
    private PublicHttpTargetPolicy targetPolicy;
    private GenericHttpSpeechSynthesisAdapter adapter;

    /**
     * 创建本地 TTS 模拟服务。
     *
     * @throws Exception 模拟服务启动失败
     */
    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        targetPolicy = Mockito.mock(PublicHttpTargetPolicy.class);
        adapter = new GenericHttpSpeechSynthesisAdapter(
                targetPolicy,
                JsonMapper.builder().build());
    }

    /**
     * 停止本地 TTS 模拟服务。
     */
    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    /**
     * 验证文本可合成为受限音频响应。
     */
    @Test
    void synthesizesBoundedAudioResponse() {
        byte[] audio = "audio-result".getBytes(StandardCharsets.UTF_8);
        server.createContext("/synthesize", exchange -> {
            assertThat(exchange.getRequestMethod()).isEqualTo("POST");
            assertThat(exchange.getRequestHeaders().getFirst("Authorization"))
                    .isEqualTo("Bearer secret-token");
            assertThat(exchange.getRequestBody().readAllBytes())
                    .asString(StandardCharsets.UTF_8)
                    .contains("\"text\":\"这是回答\"");
            exchange.getResponseHeaders().set("Content-Type", "audio/mpeg");
            exchange.getResponseHeaders().set("X-Audio-Duration-Ms", "2400");
            exchange.sendResponseHeaders(200, audio.length);
            exchange.getResponseBody().write(audio);
            exchange.close();
        });

        var result = adapter.synthesize(request(
                Map.of(
                        "synthesizePath", "/synthesize",
                        "requestTimeoutMs", 2000,
                        "maxTextCharacters", 100,
                        "maxResponseBytes", 2048,
                        "allowedResponseContentTypes", List.of("audio/mpeg")),
                "这是回答"));

        assertThat(result.audio()).isEqualTo(audio);
        assertThat(result.contentType()).isEqualTo("audio/mpeg");
        assertThat(result.durationMs()).isEqualTo(2400L);
        verify(targetPolicy).validate(any(), anySet());
    }

    /**
     * 验证超长文本和超限音频响应都返回稳定脱敏错误。
     */
    @Test
    void rejectsOversizedTextAndAudioResponse() {
        assertThatThrownBy(() -> adapter.synthesize(request(
                        Map.of(
                                "synthesizePath", "/synthesize",
                                "maxTextCharacters", 2),
                        "这是回答")))
                .isInstanceOf(SpeechProcessingException.class)
                .hasMessage("语音合成失败");

        server.createContext("/synthesize", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] response = "sensitive-audio-body".repeat(20)
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "audio/mpeg");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });

        assertThatThrownBy(() -> adapter.synthesize(request(
                        Map.of(
                                "synthesizePath", "/synthesize",
                                "requestTimeoutMs", 2000,
                                "maxTextCharacters", 100,
                                "maxResponseBytes", 64,
                                "allowedResponseContentTypes", List.of("audio/mpeg")),
                        "这是回答")))
                .isInstanceOf(SpeechProcessingException.class)
                .hasMessage("语音合成失败")
                .hasMessageNotContaining("sensitive-audio-body");
    }

    /**
     * 创建固定 TTS 请求。
     *
     * @param config 非敏感配置
     * @param text 待合成文本
     * @return TTS 请求
     */
    private SpeechSynthesisRequest request(
            Map<String, Object> config,
            String text) {
        return new SpeechSynthesisRequest(
                text,
                new ExternalServiceRuntimeConfiguration(
                        61L,
                        "TTS",
                        "GENERIC_HTTP",
                        "http://127.0.0.1:" + server.getAddress().getPort(),
                        1,
                        config,
                        "secret-token"));
    }
}
