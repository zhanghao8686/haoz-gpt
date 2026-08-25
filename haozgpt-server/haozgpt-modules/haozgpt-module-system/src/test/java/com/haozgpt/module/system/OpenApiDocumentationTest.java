package com.haozgpt.module.system;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class OpenApiDocumentationTest {

    private static final Path PROJECT_ROOT =
            Path.of(System.getProperty("basedir"), "..", "..", "..")
                    .toAbsolutePath()
                    .normalize();
    private static final List<Path> REQUIRED_FILES = List.of(
            Path.of("docs/open-api.md"),
            Path.of("docs/examples/open-api-client.mjs"),
            Path.of("docs/examples/open-api-sse.mjs"),
            Path.of("docs/examples/webhook-receiver.mjs"));
    private static final List<Pattern> LITERAL_SECRET_PATTERNS = List.of(
            Pattern.compile(
                    "(?i)Bearer\\s+(?!<|\\$\\{|process\\.env)"
                            + "[A-Za-z0-9._-]{8,}"),
            Pattern.compile(
                    "(?i)Cookie\\s*:\\s*(?!<|\\$\\{|process\\.env)"
                            + "[^\\s`\"']{8,}"),
            Pattern.compile("(?i)\\bsk-[A-Za-z0-9_-]{8,}\\b"),
            Pattern.compile("(?i)\\bwhsec_[A-Za-z0-9_-]{8,}\\b"));

    /**
     * 验证开放平台资料齐全且不包含可用字面凭证。
     *
     * @throws Exception 文档读取失败
     */
    @Test
    void providesSafeOpenApiDocumentationAndExamples()
            throws Exception {
        for (Path relativePath : REQUIRED_FILES) {
            Path file = PROJECT_ROOT.resolve(relativePath);
            assertThat(file).isRegularFile();
            String content = Files.readString(file);
            assertThat(content).isNotBlank();
            for (Pattern pattern : LITERAL_SECRET_PATTERNS) {
                assertThat(pattern.matcher(content).find())
                        .as("%s 不应包含可用字面凭证", relativePath)
                        .isFalse();
            }
        }

        String documentation = Files.readString(
                PROJECT_ROOT.resolve("docs/open-api.md"));
        assertThat(documentation)
                .contains(
                        "/api/open/v1",
                        "Authorization: Bearer <YOUR_API_KEY>",
                        "Idempotency-Key",
                        "X-Request-Id",
                        "X-Trace-Id",
                        "text/event-stream",
                        "X-HaozGPT-Signature",
                        "application/problem+json");
    }
}
