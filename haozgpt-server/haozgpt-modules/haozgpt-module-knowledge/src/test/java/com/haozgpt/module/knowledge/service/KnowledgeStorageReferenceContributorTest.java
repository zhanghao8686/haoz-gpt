package com.haozgpt.module.knowledge.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.ImportFileStorageReference;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository.DocumentStorageReference;
import java.util.List;
import org.junit.jupiter.api.Test;

class KnowledgeStorageReferenceContributorTest {

    /**
     * 验证 Knowledge 贡献者合并正式文档和暂存文件并保留资源身份。
     */
    @Test
    void contributesDocumentAndImportFileReferences() {
        KnowledgeRepository knowledgeRepository =
                mock(KnowledgeRepository.class);
        KnowledgeImportRepository importRepository =
                mock(KnowledgeImportRepository.class);
        when(knowledgeRepository.findStorageReferences()).thenReturn(List.of(
                new DocumentStorageReference(
                        5L,
                        "MINIO",
                        "knowledge",
                        "documents/5.pdf",
                        20L)));
        when(importRepository.findStorageReferences()).thenReturn(List.of(
                new ImportFileStorageReference(
                        9L,
                        4L,
                        "MINIO",
                        "knowledge",
                        "imports/9.pdf",
                        21L)));

        var references = new KnowledgeStorageReferenceContributor(
                        knowledgeRepository,
                        importRepository)
                .currentReferences();

        assertThat(references)
                .extracting(reference ->
                        reference.module()
                                + "/"
                                + reference.resourceType()
                                + "/"
                                + reference.resourceId())
                .containsExactly(
                        "KNOWLEDGE/KNOWLEDGE_DOCUMENT/5",
                        "KNOWLEDGE/KNOWLEDGE_IMPORT_FILE/9");
    }
}
