package com.haozgpt.module.system.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.system.repository.OpenApiAccessLogRepository;
import com.haozgpt.module.system.repository.OpenApiAccessLogRepository.AccessLogPageRecord;
import com.haozgpt.module.system.repository.OpenApiAccessLogRepository.AccessLogQuery;
import com.haozgpt.module.system.repository.OpenApiAccessLogRepository.AccessLogRecord;
import com.haozgpt.module.system.service.OpenApiAccessLogService.OpenApiAccessCommand;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

class OpenApiAccessLogServiceTest {

    @Mock
    private OpenApiAccessLogRepository repository;

    private OpenApiAccessLogService service;

    /**
     * 创建开放访问日志服务测试对象。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new OpenApiAccessLogService(repository);
    }

    /**
     * 验证访问日志支持关键字段分页，并脱敏失败摘要。
     */
    @Test
    void listsAndRecordsSanitizedOpenApiAccessFacts() {
        OffsetDateTime now =
                OffsetDateTime.of(2026, 8, 20, 8, 0, 0, 0, ZoneOffset.UTC);
        AccessLogRecord record = new AccessLogRecord(
                31L,
                "OPEN_API",
                7L,
                null,
                null,
                null,
                null,
                null,
                "request-1",
                "trace-1",
                null,
                "idem-1",
                null,
                "POST",
                "/api/open/v1/agents/{agentId}/conversations",
                403,
                "HIGH",
                18L,
                "open-api-scope-denied",
                "缺少要求的 Scope",
                null,
                now);
        AccessLogQuery query = new AccessLogQuery(
                1,
                20,
                "request-1",
                "trace-1",
                7L,
                "/api/open/v1/agents/{agentId}/conversations",
                403);
        when(repository.findPage(query)).thenReturn(
                new AccessLogPageRecord(List.of(record), 1L));

        var page = service.list(
                1,
                20,
                "request-1",
                "trace-1",
                7L,
                "/api/open/v1/agents/{agentId}/conversations",
                403);
        service.recordOpenApi(new OpenApiAccessCommand(
                7L,
                "request-2",
                "trace-2",
                "idem-2",
                "POST",
                "/api/open/v1/knowledge-bases",
                401,
                23L,
                "open-api-key-invalid",
                "Authorization=Bearer visible-token "
                        + "Cookie=session-secret api_key=sk-visible-secret"));

        assertThat(page.items())
                .singleElement()
                .satisfies(item -> {
                    assertThat(item.requestId()).isEqualTo("request-1");
                    assertThat(item.traceId()).isEqualTo("trace-1");
                    assertThat(item.responseStatus()).isEqualTo(403);
                });
        ArgumentCaptor<AccessLogRecord> captor =
                ArgumentCaptor.forClass(AccessLogRecord.class);
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().riskLevel()).isEqualTo("HIGH");
        assertThat(captor.getValue().errorSummary())
                .doesNotContain(
                        "visible-token",
                        "session-secret",
                        "sk-visible-secret")
                .contains("***");
    }
}
