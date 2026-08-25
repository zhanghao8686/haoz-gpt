package com.haozgpt.module.agent.service;

import com.haozgpt.module.agent.repository.AnalyticsRepository;
import com.haozgpt.module.agent.repository.AnalyticsRepository.AnalyticsOverview;
import com.haozgpt.module.agent.repository.AnalyticsRepository.AnalyticsQuery;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.OffsetDateTime;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class AnalyticsService {

    private final AnalyticsRepository repository;

    /**
     * 创建问答统计服务。
     *
     * @param repository 统计仓储
     */
    public AnalyticsService(AnalyticsRepository repository) {
        this.repository = repository;
    }

    /**
     * 查询问答总览并校验时间范围。
     *
     * @param query 多维筛选
     * @return 问答总览
     */
    public AnalyticsOverview overview(AnalyticsOverviewQuery query) {
        if (query.createdFrom() != null
                && query.createdTo() != null
                && !query.createdTo().isAfter(query.createdFrom())) {
            throw new HaozGptProblemException(
                    HttpStatus.BAD_REQUEST,
                    "analytics-range-invalid",
                    "统计时间范围无效",
                    "统计结束时间必须晚于开始时间");
        }
        return repository.findOverview(new AnalyticsQuery(
                query.createdFrom(),
                query.createdTo(),
                query.agentId(),
                query.channelId(),
                query.knowledgeBaseId(),
                normalize(query.subjectKeyHash())));
    }

    /**
     * 规范化可选筛选文本。
     *
     * @param value 原始文本
     * @return 规范文本
     */
    private String normalize(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    public record AnalyticsOverviewQuery(
            OffsetDateTime createdFrom,
            OffsetDateTime createdTo,
            Long agentId,
            Long channelId,
            Long knowledgeBaseId,
            String subjectKeyHash) {
    }
}
