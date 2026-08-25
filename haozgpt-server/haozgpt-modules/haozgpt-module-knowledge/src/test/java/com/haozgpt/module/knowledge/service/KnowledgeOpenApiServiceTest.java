package com.haozgpt.module.knowledge.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.ai.core.model.ChatResult;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.Citation;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.SearchResult;
import com.haozgpt.module.knowledge.document.Cl100kTokenCounter;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository.ActiveChunkRecord;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository.ActiveChunkIndexInput;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository.DocumentRecord;
import com.haozgpt.module.knowledge.service.KnowledgeOpenApiService.AnswerCommand;
import com.haozgpt.module.knowledge.service.KnowledgeOpenApiService.ChunkCommand;
import com.haozgpt.vector.core.model.VectorRecord;
import com.haozgpt.vector.core.port.VectorStore;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class KnowledgeOpenApiServiceTest {

    @Mock
    private KnowledgeRepository repository;

    @Mock
    private KnowledgeRetrievalApi retrievalApi;

    @Mock
    private KnowledgeModelInvoker modelInvoker;

    @Mock
    private VectorStore vectorStore;

    private KnowledgeOpenApiService service;

    /**
     * 创建知识开放服务测试对象。
     */
    @BeforeEach
    void setUp() {
        service = new KnowledgeOpenApiService(
                repository,
                retrievalApi,
                modelInvoker,
                vectorStore,
                new Cl100kTokenCounter());
    }

    /**
     * 验证手工分片替换会同步刷新当前文档向量。
     */
    @Test
    void replacesChunksAndRebuildsDocumentVectors() {
        when(repository.findDocument(15L)).thenReturn(document());
        when(repository.findActiveDocumentVectorRecordIds(15L))
                .thenReturn(List.of(900L));
        when(repository.findActiveChunkIndexInputs(15L)).thenReturn(List.of(
                new ActiveChunkIndexInput(
                        901L,
                        "固定发薪日为每月 10 日。",
                        2L,
                        4L)));
        when(repository.findActiveChunks(15L)).thenReturn(List.of(
                new ActiveChunkRecord(
                        81L,
                        15L,
                        4L,
                        0,
                        "薪资",
                        null,
                        "固定发薪日为每月 10 日。",
                        12)));
        when(modelInvoker.embed(eq(2L), any()))
                .thenReturn(List.of(List.of(0.1, 0.2)));

        var result = service.replaceChunks(
                15L,
                List.of(new ChunkCommand(
                        "薪资",
                        null,
                        "固定发薪日为每月 10 日。")));

        assertThat(result).hasSize(1);
        verify(vectorStore).deleteRecords("KNOWLEDGE", 9L, List.of(900L));
        verify(repository).replaceChunks(eq(15L), eq(4L), any());
        verify(vectorStore).upsert(List.of(new VectorRecord(
                "KNOWLEDGE",
                9L,
                901L,
                4L,
                2L,
                List.of(0.1, 0.2))));
    }

    /**
     * 验证知识回答只使用检索引用构造模型上下文。
     */
    @Test
    void answersWithRetrievedCitations() {
        Citation citation = new Citation(
                15L,
                "薪资与福利政策.md",
                "薪资",
                81L,
                "固定发薪日为每月 10 日。",
                0,
                12,
                4L,
                0.91,
                null,
                null,
                null,
                "SEMANTIC",
                null,
                1,
                "CONTENT",
                null,
                null);
        when(retrievalApi.search(any()))
                .thenReturn(new SearchResult(false, List.of(citation), List.of()));
        when(modelInvoker.chat(eq(1L), any()))
                .thenReturn(new ChatResult("固定发薪日为每月 10 日。"));

        var answer = service.answer(
                9L,
                new AnswerCommand(
                        "固定发薪日是几号？",
                        1L,
                        "HYBRID",
                        null,
                        null,
                        3000,
                        5,
                        "req-answer",
                        "trace-answer"));

        assertThat(answer.answer()).isEqualTo("固定发薪日为每月 10 日。");
        assertThat(answer.citations()).containsExactly(citation);
        assertThat(answer.traceId()).isEqualTo("trace-answer");
    }

    /**
     * 创建可手工维护分片的文档。
     *
     * @return 文档记录
     */
    private DocumentRecord document() {
        return new DocumentRecord(
                15L,
                9L,
                "薪资与福利政策.md",
                "MINIO",
                "haozgpt",
                "knowledge/9/15/file",
                "text/markdown",
                100L,
                "hash",
                "AVAILABLE",
                null,
                null,
                4L,
                "CHUNK",
                "PARAGRAPH",
                0,
                1,
                Instant.parse("2026-08-20T08:00:00Z"),
                1);
    }
}
