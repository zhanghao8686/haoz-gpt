package com.haozgpt.module.system.api;

import java.util.List;

/**
 * 各业务模块贡献当前有效对象存储引用快照的跨模块端口。
 */
public interface StorageReferenceContributor {

    /**
     * 返回当前模块仍然有效的对象存储引用快照。
     *
     * @return 有效对象引用
     */
    List<StorageReference> currentReferences();

    record StorageReference(
            String module,
            String resourceType,
            String resourceId,
            String storageType,
            String bucket,
            String objectKey,
            Long size) {

        /**
         * 校验跨模块对象引用包含完整定位且大小有效。
         */
        public StorageReference {
            if (isBlank(module)
                    || isBlank(resourceType)
                    || isBlank(resourceId)
                    || isBlank(storageType)
                    || isBlank(bucket)
                    || isBlank(objectKey)) {
                throw new IllegalArgumentException("对象存储引用不完整");
            }
            if (size != null && size < 0) {
                throw new IllegalArgumentException("对象存储引用大小不能为负数");
            }
            module = module.trim();
            resourceType = resourceType.trim();
            resourceId = resourceId.trim();
            storageType = storageType.trim();
            bucket = bucket.trim();
            objectKey = objectKey.trim();
        }

        /**
         * 判断文本是否为空。
         *
         * @param value 待检查文本
         * @return 是否为空
         */
        private static boolean isBlank(String value) {
            return value == null || value.isBlank();
        }
    }
}
