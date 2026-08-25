package com.haozgpt.module.system.service;

import com.haozgpt.module.system.api.StorageReferenceContributor;
import com.haozgpt.module.system.api.StorageReferenceContributor.StorageReference;
import com.haozgpt.module.system.repository.StorageGovernanceRepository;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 向存储治理扫描贡献 System 当前有效的清单和归档对象引用。
 */
@Component
public class SystemStorageReferenceContributor
        implements StorageReferenceContributor {

    private final StorageGovernanceRepository repository;

    /**
     * 创建 System 对象引用贡献者。
     *
     * @param repository 存储治理仓储
     */
    public SystemStorageReferenceContributor(
            StorageGovernanceRepository repository) {
        this.repository = repository;
    }

    /**
     * 返回已完成扫描清单、归档批次清单和归档项对象引用。
     *
     * @return System 自有对象引用
     */
    @Override
    public List<StorageReference> currentReferences() {
        return repository.findSystemStorageReferences().stream()
                .map(reference -> new StorageReference(
                        "SYSTEM",
                        reference.resourceType(),
                        reference.resourceId(),
                        reference.storageType(),
                        reference.bucket(),
                        reference.objectKey(),
                        reference.size()))
                .toList();
    }
}
