package com.haozgpt.vector.core.port;

import com.haozgpt.vector.core.model.VectorRecord;
import com.haozgpt.vector.core.model.VectorSearchHit;
import com.haozgpt.vector.core.model.VectorSearchRequest;
import java.util.List;

public interface VectorStore {

    /**
     * 返回当前部署使用的向量维度。
     *
     * @return 向量维度
     */
    int dimension();

    /**
     * 批量新增或更新向量记录，相同业务键重复写入保持幂等。
     *
     * @param records 待写入记录
     */
    void upsert(List<VectorRecord> records);

    /**
     * 删除指定命名空间、范围和索引版本的全部向量。
     *
     * @param namespace 命名空间
     * @param scopeId 范围主键
     * @param indexVersion 索引版本
     */
    void deleteVersion(String namespace, long scopeId, long indexVersion);

    /**
     * 跨索引版本删除指定范围内的一组向量记录。
     *
     * @param namespace 命名空间
     * @param scopeId 范围主键
     * @param recordIds 记录主键
     */
    void deleteRecords(String namespace, long scopeId, List<Long> recordIds);

    /**
     * 在指定范围和版本内按余弦距离检索最近向量。
     *
     * @param request 检索请求
     * @return 按相似度降序排列的命中记录
     */
    List<VectorSearchHit> search(VectorSearchRequest request);
}
