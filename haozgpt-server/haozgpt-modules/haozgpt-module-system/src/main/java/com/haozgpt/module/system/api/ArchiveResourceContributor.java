package com.haozgpt.module.system.api;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * 各业务模块显式贡献可归档资源的导出、清理和恢复能力。
 */
public interface ArchiveResourceContributor {

    /**
     * 返回当前归档器支持的编译期资源类型。
     *
     * @return 资源类型集合
     */
    Set<String> supportedResourceTypes();

    /**
     * 导出截止时间前符合条件的有界资源集合。
     *
     * @param selection 归档选择条件
     * @return 待归档负载
     */
    List<ArchivePayload> export(ArchiveSelection selection);

    /**
     * 返回归档负载恢复前必须先存在的父资源。
     *
     * @param resourceType 资源类型
     * @param payloadJson 归档负载 JSON
     * @return 父资源引用
     */
    default List<ArchiveResourceReference> parentResources(
            String resourceType,
            String payloadJson) {
        return List.of();
    }

    /**
     * 生成与实际导出使用同一选择规则的预览。
     *
     * @param selection 归档选择条件
     * @return 归档预览
     */
    default ArchivePreview preview(ArchiveSelection selection) {
        List<ArchivePayload> payloads = export(selection);
        long estimatedBytes = payloads.stream()
                .mapToLong(payload -> payload.payloadJson()
                        .getBytes(StandardCharsets.UTF_8).length)
                .sum();
        Instant rangeStart = payloads.stream()
                .map(ArchivePayload::occurredAt)
                .min(Comparator.naturalOrder())
                .orElse(null);
        Instant rangeEnd = payloads.stream()
                .map(ArchivePayload::occurredAt)
                .max(Comparator.naturalOrder())
                .orElse(null);
        return new ArchivePreview(
                payloads.size(),
                estimatedBytes,
                rangeStart,
                rangeEnd);
    }

    /**
     * 仅在热数据仍与导出负载一致时清理资源。
     *
     * @param resourceType 资源类型
     * @param resourceId 资源主键
     * @param payloadJson 已导出的规范 JSON
     * @return 清理结果
     */
    PurgeResult purge(
            String resourceType,
            String resourceId,
            String payloadJson);

    /**
     * 恢复一条资源；同主键不同内容时必须返回冲突且不覆盖。
     *
     * @param resourceType 资源类型
     * @param resourceId 资源主键
     * @param payloadJson 已校验的归档 JSON
     * @return 恢复结果
     */
    RestoreResult restore(
            String resourceType,
            String resourceId,
            String payloadJson);

    enum PurgeResult {
        PURGED,
        ALREADY_ABSENT,
        CONFLICT
    }

    enum RestoreResult {
        RESTORED,
        IDEMPOTENT,
        CONFLICT
    }

    record ArchiveSelection(
            String resourceType,
            Instant cutoff,
            int limit) {

        /**
         * 校验归档选择条件完整且批次有界。
         */
        public ArchiveSelection {
            if (resourceType == null || resourceType.isBlank()) {
                throw new IllegalArgumentException("归档资源类型不能为空");
            }
            if (cutoff == null) {
                throw new IllegalArgumentException("归档截止时间不能为空");
            }
            if (limit < 1 || limit > 1000) {
                throw new IllegalArgumentException("单批归档数量必须在 1 到 1000 之间");
            }
            resourceType = resourceType.trim();
        }
    }

    record ArchivePreview(
            long itemCount,
            long estimatedBytes,
            Instant rangeStart,
            Instant rangeEnd) {
    }

    record ArchiveResourceReference(
            String resourceType,
            String resourceId) {

        /**
         * 校验父资源引用具有稳定类型和主键。
         */
        public ArchiveResourceReference {
            if (resourceType == null
                    || resourceType.isBlank()
                    || resourceId == null
                    || resourceId.isBlank()) {
                throw new IllegalArgumentException("归档父资源引用不完整");
            }
            resourceType = resourceType.trim();
            resourceId = resourceId.trim();
        }
    }

    record ArchivePayload(
            String resourceType,
            String resourceId,
            int restoreOrder,
            Instant occurredAt,
            String payloadJson) {

        /**
         * 校验归档负载具有稳定资源标识、顺序和正文。
         */
        public ArchivePayload {
            if (resourceType == null
                    || resourceType.isBlank()
                    || resourceId == null
                    || resourceId.isBlank()
                    || occurredAt == null
                    || payloadJson == null
                    || payloadJson.isBlank()) {
                throw new IllegalArgumentException("归档负载不完整");
            }
            if (restoreOrder < 0) {
                throw new IllegalArgumentException("恢复顺序不能为负数");
            }
            resourceType = resourceType.trim();
            resourceId = resourceId.trim();
        }
    }
}
