package com.haozgpt.module.system.service;

import com.haozgpt.module.system.api.ArchiveReferenceGuardApi;
import com.haozgpt.module.system.repository.WebhookRepository;
import com.haozgpt.module.system.repository.WebhookRepository.WebhookDeliveryRecord;
import com.haozgpt.module.system.repository.WebhookRepository.WebhookDeliveryQuery;
import com.haozgpt.module.system.repository.WebhookRepository.WebhookSubscriptionRecord;
import com.haozgpt.module.system.repository.WebhookRepository.WebhookSubscriptionQuery;
import com.haozgpt.operatelog.core.OperateLogRecorder;
import com.haozgpt.security.core.AesGcmCredentialCipher;
import com.haozgpt.security.core.PublicHttpTargetPolicy;
import com.haozgpt.security.core.PublicHttpTargetPolicy.TargetRejectedException;
import com.haozgpt.web.error.HaozGptProblemException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
public class WebhookService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Pattern EVENT_TYPE_PATTERN =
            Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Pattern HOST_PATTERN =
            Pattern.compile("[A-Za-z0-9.-]{1,253}");
    private static final TypeReference<Set<String>> STRING_SET_TYPE =
            new TypeReference<>() {
            };

    private final WebhookRepository repository;
    private final AesGcmCredentialCipher credentialCipher;
    private final PublicHttpTargetPolicy targetPolicy;
    private final ObjectMapper objectMapper;
    private final OperateLogRecorder operateLogRecorder;
    private final ArchiveReferenceGuardApi archiveReferenceGuardApi;

    /**
     * 创建 Webhook 服务。
     *
     * @param repository Webhook 仓储
     * @param credentialCipher 凭证加密器
     * @param targetPolicy 公网目标策略
     * @param objectMapper JSON 编解码器
     * @param operateLogRecorder 操作日志记录器
     * @param archiveReferenceGuardApi 归档引用守卫
     */
    public WebhookService(
            WebhookRepository repository,
            AesGcmCredentialCipher credentialCipher,
            PublicHttpTargetPolicy targetPolicy,
            ObjectMapper objectMapper,
            OperateLogRecorder operateLogRecorder,
            ArchiveReferenceGuardApi archiveReferenceGuardApi) {
        this.repository = repository;
        this.credentialCipher = credentialCipher;
        this.targetPolicy = targetPolicy;
        this.objectMapper = objectMapper;
        this.operateLogRecorder = operateLogRecorder;
        this.archiveReferenceGuardApi = archiveReferenceGuardApi;
    }

    /**
     * 创建 Webhook 订阅，签名密钥只在本次结果返回。
     *
     * @param command 订阅配置
     * @return 创建结果
     */
    @Transactional
    public CreatedWebhookView create(WebhookCommand command) {
        NormalizedCommand normalized = normalize(command);
        String signingSecret = generateSigningSecret();
        WebhookSubscriptionRecord record =
                new WebhookSubscriptionRecord(
                        null,
                        normalized.apiKeyId(),
                        normalized.name(),
                        normalized.callbackUri().toString(),
                        writeJson(normalized.eventTypes()),
                        credentialCipher.encrypt(signingSecret),
                        writeJson(normalized.allowedHosts()),
                        normalized.status(),
                        null,
                        null);
        try {
            WebhookSubscriptionRecord created =
                    repository.create(record);
            operateLogRecorder.recordSuccess(
                    "WEBHOOK_SUBSCRIPTION_CREATE",
                    "WEBHOOK_SUBSCRIPTION",
                    created.id(),
                    Map.of(
                            "apiKeyId",
                            created.apiKeyId(),
                            "name",
                            created.name(),
                            "status",
                            created.status()));
            return new CreatedWebhookView(
                    created.id(),
                    created.apiKeyId(),
                    created.name(),
                    created.callbackUrl(),
                    normalized.eventTypes(),
                    normalized.allowedHosts(),
                    created.status(),
                    created.createdAt(),
                    created.updatedAt(),
                    signingSecret);
        } catch (DataIntegrityViolationException exception) {
            throw conflict("同一 API Key 下的 Webhook 名称不能重复");
        }
    }

    /**
     * 分页查询 Webhook 订阅。
     *
     * @param page 页码
     * @param size 每页数量
     * @param apiKeyId 可选平台 Key 主键
     * @param status 可选订阅状态
     * @return Webhook 订阅分页
     */
    public WebhookPage list(
            int page,
            int size,
            Long apiKeyId,
            String status) {
        validatePage(page, size);
        validateOptionalId(apiKeyId, "API Key 主键");
        String normalizedStatus = status == null || status.isBlank()
                ? null
                : normalizeStatus(status);
        var result = repository.findSubscriptionPage(
                new WebhookSubscriptionQuery(
                        page,
                        size,
                        apiKeyId,
                        normalizedStatus));
        return new WebhookPage(
                page,
                size,
                result.total(),
                totalPages(result.total(), size),
                result.items().stream()
                        .map(this::toView)
                        .toList());
    }

    /**
     * 分页查询 Webhook 投递记录。
     *
     * @param page 页码
     * @param size 每页数量
     * @param apiKeyId 可选平台 Key 主键
     * @param subscriptionId 可选订阅主键
     * @param status 可选投递状态
     * @return Webhook 投递分页
     */
    public WebhookDeliveryPage listDeliveries(
            int page,
            int size,
            Long apiKeyId,
            Long subscriptionId,
            String status) {
        validatePage(page, size);
        validateOptionalId(apiKeyId, "API Key 主键");
        validateOptionalId(subscriptionId, "Webhook 订阅主键");
        String normalizedStatus = status == null || status.isBlank()
                ? null
                : normalizeDeliveryStatus(status);
        var result = repository.findDeliveryPage(
                new WebhookDeliveryQuery(
                        page,
                        size,
                        apiKeyId,
                        subscriptionId,
                        normalizedStatus));
        return new WebhookDeliveryPage(
                page,
                size,
                result.total(),
                totalPages(result.total(), size),
                result.items().stream()
                        .map(this::toView)
                        .toList());
    }

    /**
     * 手工重试一条失败的 Webhook 投递。
     *
     * @param deliveryId 投递主键
     * @return 重置后的投递
     */
    @Transactional
    public WebhookDeliveryView retryDelivery(long deliveryId) {
        if (deliveryId <= 0) {
            throw deliveryNotRetryable();
        }
        WebhookDeliveryRecord retried = repository
                .retryDelivery(deliveryId)
                .orElseThrow(this::deliveryNotRetryable);
        operateLogRecorder.recordSuccess(
                "WEBHOOK_DELIVERY_RETRY",
                "WEBHOOK_DELIVERY",
                deliveryId,
                Map.of(
                        "subscriptionId",
                        retried.subscriptionId()));
        return toView(retried);
    }

    /**
     * 更新 Webhook 订阅并保留原签名密钥。
     *
     * @param subscriptionId 订阅主键
     * @param command 订阅配置
     * @return 更新后的订阅
     */
    @Transactional
    public WebhookView update(
            long subscriptionId,
            WebhookCommand command) {
        WebhookSubscriptionRecord existing =
                requireSubscription(subscriptionId);
        NormalizedCommand normalized = normalize(command);
        WebhookSubscriptionRecord updated =
                new WebhookSubscriptionRecord(
                        existing.id(),
                        normalized.apiKeyId(),
                        normalized.name(),
                        normalized.callbackUri().toString(),
                        writeJson(normalized.eventTypes()),
                        existing.encryptedSigningSecret(),
                        writeJson(normalized.allowedHosts()),
                        normalized.status(),
                        existing.createdAt(),
                        existing.updatedAt());
        try {
            if (!repository.update(updated)) {
                throw notFound();
            }
        } catch (DataIntegrityViolationException exception) {
            throw conflict("同一 API Key 下的 Webhook 名称不能重复");
        }
        WebhookView view = toView(updated);
        operateLogRecorder.recordSuccess(
                "WEBHOOK_SUBSCRIPTION_UPDATE",
                "WEBHOOK_SUBSCRIPTION",
                subscriptionId,
                Map.of(
                        "apiKeyId",
                        view.apiKeyId(),
                        "name",
                        view.name(),
                        "status",
                        view.status()));
        return view;
    }

    /**
     * 删除没有投递历史的 Webhook 订阅。
     *
     * @param subscriptionId 订阅主键
     */
    @Transactional
    public void delete(long subscriptionId) {
        WebhookSubscriptionRecord existing =
                requireSubscription(subscriptionId);
        if (archiveReferenceGuardApi.hasExternalReferences(
                "WEBHOOK_SUBSCRIPTION",
                Long.toString(subscriptionId))) {
            throw conflict(
                    "已有归档投递历史的 Webhook 只能停用，不能删除");
        }
        if (!repository.delete(subscriptionId)) {
            throw conflict("已有投递历史的 Webhook 只能停用，不能删除");
        }
        operateLogRecorder.recordSuccess(
                "WEBHOOK_SUBSCRIPTION_DELETE",
                "WEBHOOK_SUBSCRIPTION",
                subscriptionId,
                Map.of(
                        "apiKeyId",
                        existing.apiKeyId(),
                        "name",
                        existing.name()));
    }

    /**
     * 为启用订阅创建一条测试投递。
     *
     * @param subscriptionId 订阅主键
     * @return 测试投递
     */
    @Transactional
    public WebhookDeliveryView enqueueTest(long subscriptionId) {
        WebhookSubscriptionRecord subscription =
                requireSubscription(subscriptionId);
        if (!"ENABLED".equals(subscription.status())) {
            throw invalid("请先启用 Webhook 订阅再发送测试事件");
        }
        OffsetDateTime sentAt = OffsetDateTime.now();
        WebhookDeliveryRecord delivery = repository.createDelivery(
                subscriptionId,
                UUID.randomUUID().toString(),
                "webhook.test",
                writeJson(Map.of(
                        "type",
                        "webhook.test",
                        "sentAt",
                        sentAt.toString())));
        operateLogRecorder.recordSuccess(
                "WEBHOOK_TEST_ENQUEUE",
                "WEBHOOK_DELIVERY",
                delivery.id(),
                Map.of("subscriptionId", subscriptionId));
        return toView(delivery);
    }

    /**
     * 查询存在的 Webhook 订阅。
     *
     * @param subscriptionId 订阅主键
     * @return Webhook 订阅
     */
    private WebhookSubscriptionRecord requireSubscription(
            long subscriptionId) {
        if (subscriptionId <= 0) {
            throw notFound();
        }
        return repository.findById(subscriptionId)
                .orElseThrow(this::notFound);
    }

    /**
     * 校验并规范化 Webhook 创建参数。
     *
     * @param command 原始命令
     * @return 规范化命令
     */
    private NormalizedCommand normalize(WebhookCommand command) {
        if (command == null || command.apiKeyId() <= 0) {
            throw invalid("API Key 主键必须为正整数");
        }
        if (!repository.apiKeyIsActive(command.apiKeyId())) {
            throw invalid("API Key 不存在、已停用或已过期");
        }
        String name = required(command.name(), 100, "Webhook 名称");
        URI callbackUri;
        try {
            callbackUri = URI.create(required(
                    command.callbackUrl(),
                    2000,
                    "Webhook 回调地址"));
        } catch (IllegalArgumentException exception) {
            throw invalid("Webhook 回调地址格式无效");
        }
        Set<String> eventTypes = normalizeEventTypes(
                command.eventTypes());
        Set<String> allowedHosts = normalizeHosts(
                command.allowedHosts());
        try {
            targetPolicy.validate(callbackUri, allowedHosts);
        } catch (TargetRejectedException exception) {
            throw new HaozGptProblemException(
                    HttpStatus.UNPROCESSABLE_CONTENT,
                    "webhook-target-rejected",
                    "Webhook 目标被拒绝",
                    exception.getMessage());
        }
        String status = normalizeStatus(command.status());
        return new NormalizedCommand(
                command.apiKeyId(),
                name,
                callbackUri,
                eventTypes,
                allowedHosts,
                status);
    }

    /**
     * 校验订阅事件类型。
     *
     * @param eventTypes 事件类型
     * @return 规范化事件类型
     */
    private Set<String> normalizeEventTypes(Set<String> eventTypes) {
        if (eventTypes == null || eventTypes.isEmpty()) {
            throw invalid("Webhook 至少订阅一个事件");
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String eventType : eventTypes) {
            String value = eventType == null
                    ? ""
                    : eventType.trim();
            if (!EVENT_TYPE_PATTERN.matcher(value).matches()) {
                throw invalid("Webhook 事件类型格式无效");
            }
            normalized.add(value);
        }
        return Set.copyOf(normalized);
    }

    /**
     * 校验并规范化订阅允许主机。
     *
     * @param allowedHosts 允许主机
     * @return 规范化主机
     */
    private Set<String> normalizeHosts(Set<String> allowedHosts) {
        if (allowedHosts == null || allowedHosts.isEmpty()) {
            throw invalid("Webhook 必须配置允许主机");
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String allowedHost : allowedHosts) {
            String host = allowedHost == null
                    ? ""
                    : allowedHost.trim().toLowerCase(Locale.ROOT);
            if (!HOST_PATTERN.matcher(host).matches()) {
                throw invalid("Webhook 允许主机格式无效");
            }
            normalized.add(host);
        }
        return Set.copyOf(normalized);
    }

    /**
     * 校验 Webhook 状态。
     *
     * @param status 原始状态
     * @return 规范化状态
     */
    private String normalizeStatus(String status) {
        String normalized = status == null
                ? "DISABLED"
                : status.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("ENABLED", "DISABLED").contains(normalized)) {
            throw invalid("Webhook 状态无效");
        }
        return normalized;
    }

    /**
     * 校验投递状态筛选值。
     *
     * @param status 原始状态
     * @return 规范化状态
     */
    private String normalizeDeliveryStatus(String status) {
        String normalized =
                status.trim().toUpperCase(Locale.ROOT);
        if (!Set.of(
                        "PENDING",
                        "RUNNING",
                        "SUCCEEDED",
                        "FAILED",
                        "CANCELLED")
                .contains(normalized)) {
            throw invalid("Webhook 投递状态无效");
        }
        return normalized;
    }

    /**
     * 校验分页参数。
     *
     * @param page 页码
     * @param size 每页数量
     */
    private void validatePage(int page, int size) {
        if (page < 1 || size < 1 || size > 100) {
            throw invalid("分页参数无效");
        }
    }

    /**
     * 校验可选主键。
     *
     * @param id 可选主键
     * @param fieldName 字段说明
     */
    private void validateOptionalId(Long id, String fieldName) {
        if (id != null && id <= 0) {
            throw invalid(fieldName + "必须为正整数");
        }
    }

    /**
     * 计算分页总页数。
     *
     * @param total 总记录数
     * @param size 每页数量
     * @return 总页数
     */
    private long totalPages(long total, int size) {
        return total == 0 ? 0 : (total + size - 1) / size;
    }

    /**
     * 校验必填文本和长度。
     *
     * @param value 原始文本
     * @param maxLength 最大长度
     * @param fieldName 字段说明
     * @return 去除首尾空白的文本
     */
    private String required(
            String value,
            int maxLength,
            String fieldName) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isEmpty()
                || normalized.getBytes(StandardCharsets.UTF_8).length
                        > maxLength * 3) {
            throw invalid(fieldName + "不能为空或过长");
        }
        if (normalized.length() > maxLength) {
            throw invalid(fieldName + "不能为空或过长");
        }
        return normalized;
    }

    /**
     * 生成高熵 Webhook 签名密钥。
     *
     * @return 签名密钥明文
     */
    private String generateSigningSecret() {
        byte[] secret = new byte[32];
        SECURE_RANDOM.nextBytes(secret);
        return "whsec_" + Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(secret);
    }

    /**
     * 将集合序列化为 JSON 数组。
     *
     * @param value 集合
     * @return JSON 文本
     */
    private String writeJson(Object value) {
        try {
            Object normalized = value instanceof Set<?> set
                    ? set.stream().map(Object::toString).sorted().toList()
                    : value;
            return objectMapper.writeValueAsString(normalized);
        } catch (JacksonException exception) {
            throw new IllegalStateException(
                    "Webhook 配置序列化失败",
                    exception);
        }
    }

    /**
     * 把订阅记录转换为不包含密钥的视图。
     *
     * @param record 订阅记录
     * @return Webhook 订阅视图
     */
    private WebhookView toView(WebhookSubscriptionRecord record) {
        try {
            return new WebhookView(
                    record.id(),
                    record.apiKeyId(),
                    record.name(),
                    record.callbackUrl(),
                    Set.copyOf(objectMapper.readValue(
                            record.eventTypesJson(),
                            STRING_SET_TYPE)),
                    Set.copyOf(objectMapper.readValue(
                            record.allowedHostsJson(),
                            STRING_SET_TYPE)),
                    record.status(),
                    record.createdAt(),
                    record.updatedAt());
        } catch (JacksonException exception) {
            throw new IllegalStateException(
                    "Webhook 配置无法读取",
                    exception);
        }
    }

    /**
     * 把投递记录转换为查询视图。
     *
     * @param record 投递记录
     * @return Webhook 投递视图
     */
    private WebhookDeliveryView toView(WebhookDeliveryRecord record) {
        return new WebhookDeliveryView(
                record.id(),
                record.subscriptionId(),
                record.eventId(),
                record.eventType(),
                record.status(),
                record.attemptCount(),
                record.availableAt(),
                record.httpStatus(),
                record.errorSummary(),
                record.deliveredAt(),
                record.createdAt(),
                record.updatedAt());
    }

    /**
     * 创建参数错误。
     *
     * @param detail 错误说明
     * @return 参数错误
     */
    private HaozGptProblemException invalid(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "webhook-invalid",
                "Webhook 配置无效",
                detail);
    }

    /**
     * 创建冲突错误。
     *
     * @param detail 错误说明
     * @return 冲突错误
     */
    private HaozGptProblemException conflict(String detail) {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "webhook-conflict",
                "Webhook 操作冲突",
                detail);
    }

    /**
     * 创建资源不存在错误。
     *
     * @return 资源不存在错误
     */
    private HaozGptProblemException notFound() {
        return new HaozGptProblemException(
                HttpStatus.NOT_FOUND,
                "webhook-not-found",
                "Webhook 不存在",
                "指定的 Webhook 订阅不存在");
    }

    /**
     * 创建投递不可重试错误。
     *
     * @return 投递不可重试错误
     */
    private HaozGptProblemException deliveryNotRetryable() {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "webhook-delivery-not-retryable",
                "Webhook 投递不能重试",
                "投递不存在或当前状态不是失败");
    }

    public record WebhookCommand(
            long apiKeyId,
            String name,
            String callbackUrl,
            Set<String> eventTypes,
            Set<String> allowedHosts,
            String status) {
    }

    public record CreatedWebhookView(
            long id,
            long apiKeyId,
            String name,
            String callbackUrl,
            Set<String> eventTypes,
            Set<String> allowedHosts,
            String status,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt,
            String signingSecret) {
    }

    public record WebhookView(
            long id,
            long apiKeyId,
            String name,
            String callbackUrl,
            Set<String> eventTypes,
            Set<String> allowedHosts,
            String status,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record WebhookDeliveryView(
            long id,
            long subscriptionId,
            String eventId,
            String eventType,
            String status,
            int attemptCount,
            OffsetDateTime availableAt,
            Integer httpStatus,
            String errorSummary,
            OffsetDateTime deliveredAt,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record WebhookPage(
            int page,
            int size,
            long total,
            long totalPages,
            List<WebhookView> items) {
    }

    public record WebhookDeliveryPage(
            int page,
            int size,
            long total,
            long totalPages,
            List<WebhookDeliveryView> items) {
    }

    private record NormalizedCommand(
            long apiKeyId,
            String name,
            URI callbackUri,
            Set<String> eventTypes,
            Set<String> allowedHosts,
            String status) {
    }
}
