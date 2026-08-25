package com.haozgpt.module.knowledge.service;

import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository;
import com.haozgpt.module.system.api.StorageReferenceContributor;
import com.haozgpt.module.system.api.StorageReferenceContributor.StorageReference;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 向 System 贡献 Knowledge 当前有效的对象存储引用。
 */
@Component
public class KnowledgeStorageReferenceContributor
        implements StorageReferenceContributor {

    private final KnowledgeRepository knowledgeRepository;
    private final KnowledgeImportRepository importRepository;

    /**
     * 创建 Knowledge 对象引用贡献者。
     *
     * @param knowledgeRepository 正式知识文档仓储
     * @param importRepository 知识导入仓储
     */
    public KnowledgeStorageReferenceContributor(
            KnowledgeRepository knowledgeRepository,
            KnowledgeImportRepository importRepository) {
        this.knowledgeRepository = knowledgeRepository;
        this.importRepository = importRepository;
    }

    /**
     * 返回正式文档和仍存在暂存文件的对象引用快照。
     *
     * @return Knowledge 对象引用
     */
    @Override
    public List<StorageReference> currentReferences() {
        List<StorageReference> references = new ArrayList<>();
        knowledgeRepository.findStorageReferences().forEach(reference ->
                references.add(new StorageReference(
                        "KNOWLEDGE",
                        "KNOWLEDGE_DOCUMENT",
                        Long.toString(reference.documentId()),
                        reference.storageType(),
                        reference.bucket(),
                        reference.objectKey(),
                        reference.contentSize())));
        importRepository.findStorageReferences().forEach(reference ->
                references.add(new StorageReference(
                        "KNOWLEDGE",
                        "KNOWLEDGE_IMPORT_FILE",
                        Long.toString(reference.fileId()),
                        reference.storageType(),
                        reference.bucket(),
                        reference.objectKey(),
                        reference.contentSize())));
        return List.copyOf(references);
    }
}
