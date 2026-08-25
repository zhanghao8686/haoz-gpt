package com.haozgpt.module.system.api;

/**
 * 在业务模块清理热数据前检查 System 所有的跨模块引用。
 */
@FunctionalInterface
public interface ArchiveReferenceGuardApi {

    /**
     * 判断指定资源是否仍被 System 模块事实引用。
     *
     * @param resourceType 资源类型
     * @param resourceId 资源主键
     * @return 存在外部引用时返回 true
     */
    boolean hasExternalReferences(
            String resourceType,
            String resourceId);
}
