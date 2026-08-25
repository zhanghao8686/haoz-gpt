package com.haozgpt.module.agent.speech;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.verify;

import com.haozgpt.module.agent.speech.SpeechRecognitionAdapter.SpeechRecognitionRequest;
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

class GenericHttpSpeechRecognitionAdapterTest {

    private HttpServer server;
    private PublicHttpTargetPolicy targetPolicy;
    private GenericHttpSpeechRecognitionAdapter adapter;

    /**
     * 创建本地 ASR 模拟服务。
     *
     * @throws Exception 模拟服务启动失败
     */
    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        targetPolicy = Mockito.mock(PublicHttpTargetPolicy.class);
        adapter = new GenericHttpSpeechRecognitionAdapter(
                targetPolicy,
                JsonMapper.builder().build());
    }

    /**
     * 停止本地 ASR 模拟服务。
     */
    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    /**
     * 验证受限音频请求返回非空转写并执行公网目标校验。
     */
    @Test
    void recognizesBoundedAudioResponse() {
        server.createContext("/recognize", exchange -> {
            assertThat(exchange.getRequestMethod()).isEqualTo("POST");
            assertThat(exchange.getRequestHeaders().getFirst("Authorization"))
                    .isEqualTo("Bearer secret-token");
            assertThat(exchange.getRequestHeaders().getFirst("Content-Type"))
                    .isEqualTo("audio/webm");
            assertThat(exchange.getRequestBody().readAllBytes())
                    .isEqualTo("voice".getBytes(StandardCharsets.UTF_8));
            byte[] response = """
                    {"transcript":"这是语音问题","durationMs":1200,
                     "rawProviderResponse":"must-not-be-used"}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });

        var result = adapter.recognize(request(
                Map.of(
                        "recognizePath", "/recognize",
                        "requestTimeoutMs", 2000,
                        "maxFileBytes", 1024,
                        "maxResponseBytes", 2048),
                "audio/webm",
                "voice".getBytes(StandardCharsets.UTF_8)));

        assertThat(result.transcript()).isEqualTo("这是语音问题");
        assertThat(result.durationMs()).isEqualTo(1200L);
        verify(targetPolicy).validate(any(), anySet());
    }

    /**
     * 验证不允许的音频类型和超限响应都返回稳定脱敏错误。
     */
    @Test
    void rejectsUnsupportedAudioAndOversizedResponse() {
        assertThatThrownBy(() -> adapter.recognize(request(
                        Map.of(
                                "recognizePath", "/recognize",
                                "allowedContentTypes", List.of("audio/wav")),
                        "audio/webm",
                        "voice".getBytes(StandardCharsets.UTF_8))))
                .isInstanceOf(SpeechProcessingException.class)
                .hasMessage("语音识别失败");

        server.createContext("/recognize", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] response = "sensitive-provider-body".repeat(20)
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });

        assertThatThrownBy(() -> adapter.recognize(request(
                        Map.of(
                                "recognizePath", "/recognize",
                                "requestTimeoutMs", 2000,
                                "maxFileBytes", 1024,
                                "maxResponseBytes", 64),
                        "audio/webm",
                        "voice".getBytes(StandardCharsets.UTF_8))))
                .isInstanceOf(SpeechProcessingException.class)
                .hasMessage("语音识别失败")
                .hasMessageNotContaining("sensitive-provider-body");
    }

    /**
     * 创建固定 ASR 请求。
     *
     * @param config 非敏感配置
     * @param contentType 音频类型
     * @param audio 音频字节
     * @return ASR 请求
     */
    private SpeechRecognitionRequest request(
            Map<String, Object> config,
            String contentType,
            byte[] audio) {
        return new SpeechRecognitionRequest(
                "question.webm",
                contentType,
                audio,
                new ExternalServiceRuntimeConfiguration(
                        51L,
                        "ASR",
                        "GENERIC_HTTP",
                        "http://127.0.0.1:" + server.getAddress().getPort(),
                        1,
                        config,
                        "secret-token"));
    }
}
