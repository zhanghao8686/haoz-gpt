package com.haozgpt.module.knowledge.service;

import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.ExpiredBatch;
import com.haozgpt.storage.core.exception.ObjectStorageException;
import com.haozgpt.storage.core.port.ObjectStorage;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 清理未确认且已经过期的知识导入批次。
 */
@Component
public class KnowledgeImportCleanupWorker {

    private final KnowledgeImportRepository importRepository;
    private final ObjectStorage objectStorage;

    /**
     * 创建知识导入清理任务。
     *
     * @param importRepository 导入仓储
     * @param objectStorage 对象存储端口
     */
    public KnowledgeImportCleanupWorker(
            KnowledgeImportRepository importRepository,
            ObjectStorage objectStorage) {
        this.importRepository = importRepository;
        this.objectStorage = objectStorage;
    }

    /**
     * 定时清理过期批次的暂存对象和数据库预览数据。
     */
    @Transactional
    @Scheduled(
            fixedDelayString = "${haozgpt.knowledge.import-cleanup.poll-interval:60000}",
            initialDelayString = "${haozgpt.knowledge.import-cleanup.initial-delay:60000}")
    public void cleanupExpired() {
        Map<Long, List<ExpiredBatch>> batches = importRepository
                .findExpiredBatches(Instant.now())
                .stream()
                .collect(java.util.stream.Collectors.groupingBy(
                        ExpiredBatch::batchId,
                        LinkedHashMap::new,
                        java.util.stream.Collectors.toList()));
        for (Map.Entry<Long, List<ExpiredBatch>> entry : batches.entrySet()) {
            if (deleteObjects(entry.getValue())) {
                importRepository.markExpired(entry.getKey());
            }
        }
    }

    /**
     * 删除一个批次中的全部暂存对象。
     *
     * @param files 批次文件
     * @return 全部删除成功时返回 true
     */
    private boolean deleteObjects(List<ExpiredBatch> files) {
        try {
            for (ExpiredBatch file : files) {
                if (file.bucket() != null && file.objectKey() != null) {
                    objectStorage.delete(file.bucket(), file.objectKey());
                }
            }
            return true;
        } catch (ObjectStorageException exception) {
            return false;
        }
    }
}
