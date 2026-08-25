package com.haozgpt.storage.core.port;

import com.haozgpt.storage.core.model.StorageCapacity;
import com.haozgpt.storage.core.model.StoredObject;
import java.io.InputStream;
import java.util.List;

public interface ObjectStorage {

    /**
     * 返回当前配置的受管默认存储桶。
     *
     * @return 默认存储桶
     */
    String defaultBucket();

    /**
     * 递归列出存储桶内匹配前缀的对象。
     *
     * @param bucket 存储桶
     * @param prefix 可选对象键前缀，为空时列出全部对象
     * @return 对象摘要列表
     */
    List<StoredObject> list(String bucket, String prefix);

    /**
     * 判断指定对象是否存在。
     *
     * @param bucket 存储桶
     * @param objectKey 对象键
     * @return 对象存在时返回 true
     */
    boolean exists(String bucket, String objectKey);

    /**
     * 统计存储桶内匹配前缀对象的已用容量。
     *
     * @param bucket 存储桶
     * @param prefix 可选对象键前缀，为空时统计全部对象
     * @return 容量摘要
     */
    StorageCapacity capacity(String bucket, String prefix);

    /**
     * 在对象存储服务端复制对象。
     *
     * @param sourceBucket 源存储桶
     * @param sourceObjectKey 源对象键
     * @param targetBucket 目标存储桶
     * @param targetObjectKey 目标对象键
     */
    void copy(
            String sourceBucket,
            String sourceObjectKey,
            String targetBucket,
            String targetObjectKey);

    /**
     * 将输入流直接保存到当前配置的对象存储桶。
     *
     * @param objectKey 对象键
     * @param inputStream 待保存内容流
     * @param contentLength 内容字节数
     * @param contentType 内容类型
     * @return 已保存对象元数据
     */
    default StoredObject save(
            String objectKey,
            InputStream inputStream,
            long contentLength,
            String contentType) {
        return save(
                defaultBucket(),
                objectKey,
                inputStream,
                contentLength,
                contentType);
    }

    /**
     * 将输入流保存到指定对象存储桶。
     *
     * @param bucket 目标存储桶
     * @param objectKey 对象键
     * @param inputStream 待保存内容流
     * @param contentLength 内容字节数
     * @param contentType 内容类型
     * @return 已保存对象元数据
     */
    StoredObject save(
            String bucket,
            String objectKey,
            InputStream inputStream,
            long contentLength,
            String contentType);

    /**
     * 打开对象读取流，调用方负责关闭。
     *
     * @param bucket 存储桶
     * @param objectKey 对象键
     * @return 对象读取流
     */
    InputStream open(String bucket, String objectKey);

    /**
     * 查询对象元数据。
     *
     * @param bucket 存储桶
     * @param objectKey 对象键
     * @return 对象元数据
     */
    StoredObject metadata(String bucket, String objectKey);

    /**
     * 删除指定对象；对象不存在时保持幂等。
     *
     * @param bucket 存储桶
     * @param objectKey 对象键
     */
    void delete(String bucket, String objectKey);
}
