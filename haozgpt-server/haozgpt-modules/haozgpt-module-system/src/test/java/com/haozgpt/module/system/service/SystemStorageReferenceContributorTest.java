package com.haozgpt.module.system.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.haozgpt.module.system.repository.StorageGovernanceRepository;
import com.haozgpt.module.system.repository.StorageGovernanceRepository.SystemStorageReference;
import java.util.List;
import org.junit.jupiter.api.Test;

class SystemStorageReferenceContributorTest {

    /**
     * 验证 System 自有仓储引用被转换为统一跨模块快照。
     */
    @Test
    void contributesSystemOwnedStorageReferences() {
        StorageGovernanceRepository repository =
                mock(StorageGovernanceRepository.class);
        when(repository.findSystemStorageReferences()).thenReturn(List.of(
                new SystemStorageReference(
                        "STORAGE_SCAN_MANIFEST",
                        "11",
                        "MINIO",
                        "haozgpt",
                        "system/manifests/11.jsonl",
                        null),
                new SystemStorageReference(
                        "ARCHIVE_ITEM_OBJECT",
                        "22",
                        "MINIO",
                        "haozgpt",
                        "archives/22.json",
                        42L)));

        var references = new SystemStorageReferenceContributor(repository)
                .currentReferences();

        assertThat(references)
                .extracting(
                        reference -> reference.module(),
                        reference -> reference.resourceType(),
                        reference -> reference.resourceId(),
                        reference -> reference.objectKey(),
                        reference -> reference.size())
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                "SYSTEM",
                                "STORAGE_SCAN_MANIFEST",
                                "11",
                                "system/manifests/11.jsonl",
                                null),
                        org.assertj.core.groups.Tuple.tuple(
                                "SYSTEM",
                                "ARCHIVE_ITEM_OBJECT",
                                "22",
                                "archives/22.json",
                                42L));
    }
}
