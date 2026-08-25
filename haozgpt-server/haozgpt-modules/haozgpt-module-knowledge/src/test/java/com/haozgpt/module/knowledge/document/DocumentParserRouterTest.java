package com.haozgpt.module.knowledge.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.knowledge.document.DocumentParserAdapter.DocumentParseRequest;
import com.haozgpt.module.knowledge.document.DocumentParserAdapter.DocumentSource;
import com.haozgpt.module.knowledge.document.DocumentParserRouter.ParserSelection;
import com.haozgpt.module.system.api.ExternalServiceConfigurationApi;
import com.haozgpt.module.system.api.ExternalServiceConfigurationSnapshot;
import com.haozgpt.module.system.api.ExternalServiceRuntimeConfiguration;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

class DocumentParserRouterTest {

    @Mock
    private DocumentParserAdapter localAdapter;

    @Mock
    private DocumentParserAdapter mineruAdapter;

    @Mock
    private ExternalServiceConfigurationApi configurationApi;

    private DocumentParserRouter router;

    /**
     * 创建解析器路由测试依赖。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        when(localAdapter.parserType()).thenReturn("LOCAL");
        when(localAdapter.providerCode()).thenReturn("LOCAL");
        when(mineruAdapter.parserType()).thenReturn("MINERU");
        when(mineruAdapter.providerCode()).thenReturn("GENERIC_HTTP");
        router = new DocumentParserRouter(
                List.of(localAdapter, mineruAdapter),
                configurationApi);
    }

    /**
     * 验证 MinerU 使用固定快照中的地址和参数，只读取当前解密凭证。
     */
    @Test
    void usesPinnedSnapshotWithCurrentCredential() {
        ExternalServiceConfigurationSnapshot snapshot =
                new ExternalServiceConfigurationSnapshot(
                        41L,
                        "文档解析",
                        "MINERU",
                        "GENERIC_HTTP",
                        "https://pinned.example.com",
                        1,
                        Map.of(
                                "parsePath", "/pinned-parse",
                                "maxResponseBytes", 2048));
        when(configurationApi.resolveRuntime(41L, "MINERU"))
                .thenReturn(new ExternalServiceRuntimeConfiguration(
                        41L,
                        "MINERU",
                        "GENERIC_HTTP",
                        "https://changed.example.com",
                        1,
                        Map.of("parsePath", "/changed-parse"),
                        "current-secret"));
        ParsedDocument parsed = new ParsedDocument(List.of(new ParsedBlock(
                "正文",
                "",
                null,
                BlockType.PARAGRAPH)));
        when(mineruAdapter.parse(any())).thenReturn(parsed);

        var result = router.parse(
                source(),
                new ParserSelection("MINERU", 41L, "FAIL", snapshot));

        assertThat(result.document()).isSameAs(parsed);
        assertThat(result.fallbackApplied()).isFalse();
        ArgumentCaptor<DocumentParseRequest> requestCaptor =
                ArgumentCaptor.forClass(DocumentParseRequest.class);
        verify(mineruAdapter).parse(requestCaptor.capture());
        assertThat(requestCaptor.getValue().configuration()).satisfies(configuration -> {
            assertThat(configuration.baseUrl()).isEqualTo("https://pinned.example.com");
            assertThat(configuration.config())
                    .containsEntry("parsePath", "/pinned-parse")
                    .doesNotContainEntry("parsePath", "/changed-parse");
            assertThat(configuration.credential()).isEqualTo("current-secret");
        });
    }

    /**
     * 验证 FAIL 策略在 MinerU 失败后终止，不能静默调用本地解析。
     */
    @Test
    void stopsWhenMineruFailsUnderFailPolicy() {
        when(configurationApi.resolveRuntime(41L, "MINERU"))
                .thenReturn(runtime());
        when(mineruAdapter.parse(any()))
                .thenThrow(new DocumentParsingException(
                        new IllegalStateException("provider failed")));

        assertThatThrownBy(() -> router.parse(
                        source(),
                        new ParserSelection("MINERU", 41L, "FAIL", snapshot())))
                .isInstanceOf(DocumentParsingException.class);

        verify(localAdapter, never()).parse(any());
    }

    /**
     * 验证 LOCAL 策略在 MinerU 失败后重新打开来源并标记已回退。
     */
    @Test
    void fallsBackToLocalParserWhenConfigured() {
        when(configurationApi.resolveRuntime(41L, "MINERU"))
                .thenReturn(runtime());
        when(mineruAdapter.parse(any()))
                .thenThrow(new DocumentParsingException(
                        new IllegalStateException("provider failed")));
        ParsedDocument local = new ParsedDocument(List.of(new ParsedBlock(
                "本地正文",
                "",
                null,
                BlockType.PARAGRAPH)));
        when(localAdapter.parse(any())).thenReturn(local);

        var result = router.parse(
                source(),
                new ParserSelection("MINERU", 41L, "LOCAL", snapshot()));

        assertThat(result.document()).isSameAs(local);
        assertThat(result.fallbackApplied()).isTrue();
        verify(localAdapter).parse(any());
    }

    /**
     * 创建固定文档来源。
     *
     * @return 文档来源
     */
    private DocumentSource source() {
        byte[] content = "正文".getBytes(StandardCharsets.UTF_8);
        return new DocumentSource(
                "guide.md",
                "text/markdown",
                content.length,
                () -> new ByteArrayInputStream(content));
    }

    /**
     * 创建固定脱敏快照。
     *
     * @return MinerU 快照
     */
    private ExternalServiceConfigurationSnapshot snapshot() {
        return new ExternalServiceConfigurationSnapshot(
                41L,
                "文档解析",
                "MINERU",
                "GENERIC_HTTP",
                "https://pinned.example.com",
                1,
                Map.of("parsePath", "/parse"));
    }

    /**
     * 创建固定运行配置。
     *
     * @return MinerU 运行配置
     */
    private ExternalServiceRuntimeConfiguration runtime() {
        return new ExternalServiceRuntimeConfiguration(
                41L,
                "MINERU",
                "GENERIC_HTTP",
                "https://pinned.example.com",
                1,
                Map.of("parsePath", "/parse"),
                "secret");
    }
}
