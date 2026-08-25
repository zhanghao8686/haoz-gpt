package com.haozgpt.storage.core.model;

/**
 * 对象存储容量摘要。
 *
 * @param usedBytes 已使用字节数
 * @param totalBytes 总容量字节数，存储服务无法提供时为空
 */
public record StorageCapacity(long usedBytes, Long totalBytes) {

    /**
     * 校验容量不能为负数，且总容量不能小于已用容量。
     *
     * @throws IllegalArgumentException 容量数据不合法时抛出
     */
    public StorageCapacity {
        if (usedBytes < 0
                || totalBytes != null && (totalBytes < 0 || totalBytes < usedBytes)) {
            throw new IllegalArgumentException("对象存储容量无效");
        }
    }
}
