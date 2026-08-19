package com.haozgpt.storage.core.port;

import com.haozgpt.storage.core.model.StoredObject;
import java.io.InputStream;

public interface ObjectStorage {

    /**
     * 将输入流直接保存到当前配置的对象存储桶。
     *
     * @param objectKey 对象键
     * @param inputStream 待保存内容流
     * @param contentLength 内容字节数
     * @param contentType 内容类型
     * @return 已保存对象元数据
     */
    StoredObject save(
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
