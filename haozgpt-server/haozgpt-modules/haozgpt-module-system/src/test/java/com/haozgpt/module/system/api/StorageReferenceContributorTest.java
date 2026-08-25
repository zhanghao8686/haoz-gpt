package com.haozgpt.module.system.api;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haozgpt.module.system.api.StorageReferenceContributor.StorageReference;
import org.junit.jupiter.api.Test;

class StorageReferenceContributorTest {

    /**
     * 验证跨模块对象引用拒绝空定位和负数大小。
     */
    @Test
    void rejectsInvalidStorageReferencesAtModuleBoundary() {
        assertThatThrownBy(() -> new StorageReference(
                        "AGENT",
                        "AGENT_DEFINITION_AVATAR",
                        "1",
                        "MINIO",
                        " ",
                        "avatars/1.png",
                        12L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("对象存储引用不完整");
        assertThatThrownBy(() -> new StorageReference(
                        "KNOWLEDGE",
                        "KNOWLEDGE_DOCUMENT",
                        "2",
                        "MINIO",
                        "knowledge",
                        "documents/2.pdf",
                        -1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("对象存储引用大小不能为负数");
    }
}
