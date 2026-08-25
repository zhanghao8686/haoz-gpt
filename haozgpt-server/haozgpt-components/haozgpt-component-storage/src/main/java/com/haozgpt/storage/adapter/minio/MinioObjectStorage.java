package com.haozgpt.storage.adapter.minio;

import com.haozgpt.storage.core.exception.ObjectStorageErrorCode;
import com.haozgpt.storage.core.exception.ObjectStorageException;
import com.haozgpt.storage.core.model.StorageCapacity;
import com.haozgpt.storage.core.model.StorageType;
import com.haozgpt.storage.core.model.StoredObject;
import com.haozgpt.storage.core.port.ObjectStorage;
import io.minio.CopyObjectArgs;
import io.minio.CopySource;
import io.minio.GetObjectArgs;
import io.minio.ListObjectsArgs;
import io.minio.MinioClient;
import io.minio.ObjectWriteResponse;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.Result;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import io.minio.errors.ErrorResponseException;
import io.minio.messages.Item;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public final class MinioObjectStorage implements ObjectStorage {

    private static final String INVALID_REQUEST_MESSAGE = "对象存储请求无效";
    private static final String NOT_FOUND_MESSAGE = "对象不存在";
    private static final String UNAVAILABLE_MESSAGE = "对象存储服务不可用";
    private static final String IO_ERROR_MESSAGE = "对象存储输入输出失败";

    private final MinioClient minioClient;
    private final String defaultBucket;

    /**
     * 创建使用指定默认桶的 MinIO 对象存储适配器。
     *
     * @param minioClient MinIO 客户端
     * @param defaultBucket 保存对象使用的默认桶
     */
    public MinioObjectStorage(MinioClient minioClient, String defaultBucket) {
        this.minioClient = Objects.requireNonNull(minioClient, "MinIO 客户端不能为空");
        this.defaultBucket = requiredText(defaultBucket);
    }

    /**
     * 返回当前配置的 MinIO 默认桶。
     *
     * @return 默认存储桶
     */
    @Override
    public String defaultBucket() {
        return defaultBucket;
    }

    /**
     * 递归列出 MinIO 中匹配前缀的对象摘要。
     *
     * @param bucket 存储桶
     * @param prefix 可选对象键前缀
     * @return 对象摘要列表
     */
    @Override
    public List<StoredObject> list(String bucket, String prefix) {
        validateBucket(bucket);
        try {
            var arguments = ListObjectsArgs.builder()
                    .bucket(bucket)
                    .recursive(true);
            if (!isBlank(prefix)) {
                arguments.prefix(prefix);
            }
            List<StoredObject> objects = new ArrayList<>();
            for (Result<Item> result : minioClient.listObjects(arguments.build())) {
                Item item = result.get();
                objects.add(new StoredObject(
                        StorageType.MINIO,
                        bucket,
                        item.objectName(),
                        null,
                        item.size(),
                        item.etag()));
            }
            return List.copyOf(objects);
        } catch (Exception exception) {
            throw mapException(exception);
        }
    }

    /**
     * 判断 MinIO 对象是否存在。
     *
     * @param bucket 存储桶
     * @param objectKey 对象键
     * @return 对象存在时返回 true
     */
    @Override
    public boolean exists(String bucket, String objectKey) {
        validateLocation(bucket, objectKey);
        try {
            minioClient.statObject(StatObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .build());
            return true;
        } catch (Exception exception) {
            ObjectStorageException storageException = mapException(exception);
            if (storageException.code() == ObjectStorageErrorCode.NOT_FOUND) {
                return false;
            }
            throw storageException;
        }
    }

    /**
     * 通过递归清单统计 MinIO 对象已用容量。
     *
     * @param bucket 存储桶
     * @param prefix 可选对象键前缀
     * @return 已用容量和未知的总容量
     */
    @Override
    public StorageCapacity capacity(String bucket, String prefix) {
        try {
            long usedBytes = 0;
            for (StoredObject storedObject : list(bucket, prefix)) {
                usedBytes = Math.addExact(usedBytes, storedObject.size());
            }
            return new StorageCapacity(usedBytes, null);
        } catch (ArithmeticException exception) {
            throw ioError();
        }
    }

    /**
     * 使用 MinIO 服务端复制对象。
     *
     * @param sourceBucket 源存储桶
     * @param sourceObjectKey 源对象键
     * @param targetBucket 目标存储桶
     * @param targetObjectKey 目标对象键
     */
    @Override
    public void copy(
            String sourceBucket,
            String sourceObjectKey,
            String targetBucket,
            String targetObjectKey) {
        validateLocation(sourceBucket, sourceObjectKey);
        validateLocation(targetBucket, targetObjectKey);
        if (sourceBucket.equals(targetBucket) && sourceObjectKey.equals(targetObjectKey)) {
            throw invalidRequest();
        }
        try {
            minioClient.copyObject(CopyObjectArgs.builder()
                    .bucket(targetBucket)
                    .object(targetObjectKey)
                    .source(CopySource.builder()
                            .bucket(sourceBucket)
                            .object(sourceObjectKey)
                            .build())
                    .build());
        } catch (Exception exception) {
            throw mapException(exception);
        }
    }

    /**
     * 将原始输入流直接保存到指定 MinIO 存储桶。
     *
     * @param bucket 目标存储桶
     * @param objectKey 对象键
     * @param inputStream 待保存内容流
     * @param contentLength 内容字节数
     * @param contentType 内容类型
     * @return 已保存对象元数据
     */
    @Override
    public StoredObject save(
            String bucket,
            String objectKey,
            InputStream inputStream,
            long contentLength,
            String contentType) {
        validateSaveRequest(
                bucket,
                objectKey,
                inputStream,
                contentLength,
                contentType);
        try {
            ObjectWriteResponse response = minioClient.putObject(PutObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .stream(inputStream, contentLength, -1)
                    .contentType(contentType)
                    .build());
            return new StoredObject(
                    StorageType.MINIO,
                    bucket,
                    objectKey,
                    contentType,
                    contentLength,
                    response.etag());
        } catch (Exception exception) {
            throw mapException(exception);
        }
    }

    /**
     * 打开 MinIO 对象读取流。
     *
     * @param bucket 存储桶
     * @param objectKey 对象键
     * @return 对象读取流
     */
    @Override
    public InputStream open(String bucket, String objectKey) {
        validateLocation(bucket, objectKey);
        try {
            InputStream inputStream = minioClient.getObject(GetObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .build());
            return new RedactingInputStream(inputStream);
        } catch (Exception exception) {
            throw mapException(exception);
        }
    }

    /**
     * 查询 MinIO 对象元数据。
     *
     * @param bucket 存储桶
     * @param objectKey 对象键
     * @return 对象元数据
     */
    @Override
    public StoredObject metadata(String bucket, String objectKey) {
        validateLocation(bucket, objectKey);
        try {
            StatObjectResponse response = minioClient.statObject(StatObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .build());
            return new StoredObject(
                    StorageType.MINIO,
                    bucket,
                    objectKey,
                    response.contentType(),
                    response.size(),
                    response.etag());
        } catch (Exception exception) {
            throw mapException(exception);
        }
    }

    /**
     * 删除 MinIO 对象。
     *
     * @param bucket 存储桶
     * @param objectKey 对象键
     */
    @Override
    public void delete(String bucket, String objectKey) {
        validateLocation(bucket, objectKey);
        try {
            minioClient.removeObject(RemoveObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .build());
        } catch (Exception exception) {
            throw mapException(exception);
        }
    }

    /**
     * 校验保存请求的必要参数。
     *
     * @param bucket 目标存储桶
     * @param objectKey 对象键
     * @param inputStream 内容流
     * @param contentLength 内容长度
     * @param contentType 内容类型
     */
    private void validateSaveRequest(
            String bucket,
            String objectKey,
            InputStream inputStream,
            long contentLength,
            String contentType) {
        if (isBlank(bucket)
                || isBlank(objectKey)
                || inputStream == null
                || contentLength < 0
                || isBlank(contentType)) {
            throw invalidRequest();
        }
    }

    /**
     * 校验对象定位信息。
     *
     * @param bucket 存储桶
     * @param objectKey 对象键
     */
    private void validateLocation(String bucket, String objectKey) {
        if (isBlank(bucket) || isBlank(objectKey)) {
            throw invalidRequest();
        }
    }

    /**
     * 校验存储桶参数。
     *
     * @param bucket 存储桶
     */
    private void validateBucket(String bucket) {
        if (isBlank(bucket)) {
            throw invalidRequest();
        }
    }

    /**
     * 将 MinIO 和输入输出异常映射为稳定平台错误。
     *
     * @param exception 底层异常
     * @return 脱敏对象存储异常
     */
    private ObjectStorageException mapException(Exception exception) {
        if (exception instanceof ObjectStorageException storageException) {
            return storageException;
        }
        if (exception instanceof IllegalArgumentException) {
            return invalidRequest();
        }
        if (exception instanceof ErrorResponseException errorResponseException) {
            return mapErrorResponse(errorResponseException);
        }
        if (hasNetworkCause(exception)) {
            return new ObjectStorageException(
                    ObjectStorageErrorCode.UNAVAILABLE, UNAVAILABLE_MESSAGE);
        }
        if (exception instanceof IOException) {
            return new ObjectStorageException(ObjectStorageErrorCode.IO_ERROR, IO_ERROR_MESSAGE);
        }
        return new ObjectStorageException(
                ObjectStorageErrorCode.UNAVAILABLE, UNAVAILABLE_MESSAGE);
    }

    /**
     * 将 MinIO 错误响应转换为稳定错误码。
     *
     * @param exception MinIO 错误响应异常
     * @return 脱敏对象存储异常
     */
    private ObjectStorageException mapErrorResponse(ErrorResponseException exception) {
        String errorCode = exception.errorResponse() == null
                ? null
                : exception.errorResponse().code();
        if ("NoSuchKey".equals(errorCode)
                || "NoSuchObject".equals(errorCode)
                || "NoSuchBucket".equals(errorCode)) {
            return new ObjectStorageException(
                    ObjectStorageErrorCode.NOT_FOUND, NOT_FOUND_MESSAGE);
        }
        if ("InvalidArgument".equals(errorCode)
                || "InvalidRequest".equals(errorCode)
                || "InvalidBucketName".equals(errorCode)
                || "InvalidObjectName".equals(errorCode)
                || "EntityTooLarge".equals(errorCode)
                || "EntityTooSmall".equals(errorCode)) {
            return invalidRequest();
        }
        return new ObjectStorageException(
                ObjectStorageErrorCode.UNAVAILABLE, UNAVAILABLE_MESSAGE);
    }

    /**
     * 判断异常链中是否包含网络连接错误。
     *
     * @param exception 底层异常
     * @return 包含网络错误时返回 true
     */
    private boolean hasNetworkCause(Throwable exception) {
        Throwable current = exception;
        while (current != null) {
            if (current instanceof ConnectException
                    || current instanceof SocketTimeoutException
                    || current instanceof UnknownHostException
                    || current instanceof SocketException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * 创建统一非法请求异常。
     *
     * @return 非法请求异常
     */
    private ObjectStorageException invalidRequest() {
        return new ObjectStorageException(
                ObjectStorageErrorCode.INVALID_REQUEST, INVALID_REQUEST_MESSAGE);
    }

    /**
     * 创建统一输入输出异常。
     *
     * @return 输入输出异常
     */
    private ObjectStorageException ioError() {
        return new ObjectStorageException(ObjectStorageErrorCode.IO_ERROR, IO_ERROR_MESSAGE);
    }

    /**
     * 判断文本是否为空。
     *
     * @param value 待检查文本
     * @return 为空时返回 true
     */
    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /**
     * 返回必填文本，缺失时阻止适配器创建。
     *
     * @param value 必填文本
     * @return 原文本
     */
    private static String requiredText(String value) {
        if (isBlank(value)) {
            throw new IllegalArgumentException("默认对象存储桶不能为空");
        }
        return value;
    }

    private final class RedactingInputStream extends FilterInputStream {

        /**
         * 创建不缓冲内容的脱敏读取流。
         *
         * @param inputStream MinIO 原始响应流
         */
        private RedactingInputStream(InputStream inputStream) {
            super(inputStream);
        }

        /**
         * 读取单个字节，并统一转换底层输入输出错误。
         *
         * @return 当前字节，读完后返回 -1
         */
        @Override
        public int read() {
            try {
                return super.read();
            } catch (IOException exception) {
                throw ioError();
            }
        }

        /**
         * 读取一段字节，并统一转换底层输入输出错误。
         *
         * @param buffer 目标缓冲区
         * @param offset 写入起点
         * @param length 最大读取长度
         * @return 实际读取长度，读完后返回 -1
         */
        @Override
        public int read(byte[] buffer, int offset, int length) {
            try {
                return super.read(buffer, offset, length);
            } catch (IOException exception) {
                throw ioError();
            }
        }

        /**
         * 跳过指定字节，并统一转换底层输入输出错误。
         *
         * @param count 计划跳过的字节数
         * @return 实际跳过的字节数
         */
        @Override
        public long skip(long count) {
            try {
                return super.skip(count);
            } catch (IOException exception) {
                throw ioError();
            }
        }

        /**
         * 查询当前可读取字节数，并统一转换底层输入输出错误。
         *
         * @return 当前可读取字节数
         */
        @Override
        public int available() {
            try {
                return super.available();
            } catch (IOException exception) {
                throw ioError();
            }
        }

        /**
         * 重置读取位置，并统一转换底层输入输出错误。
         */
        @Override
        public void reset() {
            try {
                super.reset();
            } catch (IOException exception) {
                throw ioError();
            }
        }

        /**
         * 关闭 MinIO 响应流，并统一转换底层输入输出错误。
         */
        @Override
        public void close() {
            try {
                super.close();
            } catch (IOException exception) {
                throw ioError();
            }
        }
    }
}
