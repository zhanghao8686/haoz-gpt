package com.haozgpt.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.storage.adapter.minio.MinioObjectStorage;
import com.haozgpt.storage.core.exception.ObjectStorageErrorCode;
import com.haozgpt.storage.core.exception.ObjectStorageException;
import com.haozgpt.storage.core.model.StorageType;
import com.haozgpt.storage.core.model.StoredObject;
import com.haozgpt.storage.core.port.ObjectStorage;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.MinioClient;
import io.minio.ObjectWriteResponse;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.Headers;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class MinioObjectStorageTest {

    private static final String BUCKET = "knowledge";
    private static final String OBJECT_KEY = "documents/demo.txt";
    private static final String CONTENT_TYPE = "text/plain";
    private static final byte[] CONTENT = "流式对象内容".getBytes(StandardCharsets.UTF_8);

    /**
     * 验证保存、打开、查询元数据和删除使用统一对象存储契约。
     */
    @Test
    void supportsObjectLifecycleContract() throws Exception {
        MinioClient minioClient = mock(MinioClient.class);
        when(minioClient.putObject(any(PutObjectArgs.class)))
                .thenReturn(writeResponse("saved-etag"));
        when(minioClient.getObject(any(GetObjectArgs.class)))
                .thenReturn(new GetObjectResponse(
                        Headers.EMPTY,
                        BUCKET,
                        null,
                        OBJECT_KEY,
                        new ByteArrayInputStream(CONTENT)));
        StatObjectResponse statObjectResponse = statResponse("saved-etag");
        when(minioClient.statObject(any(StatObjectArgs.class)))
                .thenReturn(statObjectResponse);
        doNothing().when(minioClient).removeObject(any(RemoveObjectArgs.class));
        ObjectStorage storage = new MinioObjectStorage(minioClient, BUCKET);

        StoredObject saved = storage.save(
                OBJECT_KEY,
                new ByteArrayInputStream(CONTENT),
                CONTENT.length,
                CONTENT_TYPE);
        byte[] opened;
        try (InputStream inputStream = storage.open(BUCKET, OBJECT_KEY)) {
            opened = inputStream.readAllBytes();
        }
        StoredObject metadata = storage.metadata(BUCKET, OBJECT_KEY);
        storage.delete(BUCKET, OBJECT_KEY);

        assertThat(saved).isEqualTo(new StoredObject(
                StorageType.MINIO,
                BUCKET,
                OBJECT_KEY,
                CONTENT_TYPE,
                CONTENT.length,
                "saved-etag"));
        assertThat(opened).isEqualTo(CONTENT);
        assertThat(metadata).isEqualTo(saved);

        ArgumentCaptor<PutObjectArgs> putCaptor = ArgumentCaptor.forClass(PutObjectArgs.class);
        verify(minioClient).putObject(putCaptor.capture());
        assertThat(putCaptor.getValue().bucket()).isEqualTo(BUCKET);
        assertThat(putCaptor.getValue().object()).isEqualTo(OBJECT_KEY);
        assertThat(putCaptor.getValue().objectSize()).isEqualTo(CONTENT.length);
        assertThat(putCaptor.getValue().contentType()).isEqualTo(CONTENT_TYPE);

        ArgumentCaptor<RemoveObjectArgs> removeCaptor =
                ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(minioClient).removeObject(removeCaptor.capture());
        assertThat(removeCaptor.getValue().bucket()).isEqualTo(BUCKET);
        assertThat(removeCaptor.getValue().object()).isEqualTo(OBJECT_KEY);
    }

    /**
     * 验证保存时直接由 MinIO SDK 消费一次性输入流，不在适配器中预读整文件。
     */
    @Test
    void streamsOneShotInputWithoutPreloading() throws Exception {
        MinioClient minioClient = mock(MinioClient.class);
        OneShotInputStream inputStream = new OneShotInputStream(CONTENT);
        when(minioClient.putObject(any(PutObjectArgs.class))).thenAnswer(invocation -> {
            assertThat(inputStream.bytesRead()).isZero();
            PutObjectArgs arguments = invocation.getArgument(0);
            ByteArrayOutputStream received = new ByteArrayOutputStream();
            arguments.stream().transferTo(received);
            assertThat(received.toByteArray()).isEqualTo(CONTENT);
            return writeResponse("stream-etag");
        });
        ObjectStorage storage = new MinioObjectStorage(minioClient, BUCKET);

        StoredObject stored =
                storage.save(OBJECT_KEY, inputStream, CONTENT.length, CONTENT_TYPE);

        assertThat(inputStream.bytesRead()).isEqualTo(CONTENT.length);
        assertThat(stored.etag()).isEqualTo("stream-etag");
    }

    /**
     * 验证 MinIO 不可连接时返回稳定且不泄露凭证的不可用错误。
     */
    @Test
    void mapsUnavailableMinioToRedactedError() throws IOException {
        String accessKey = "access-key-must-not-leak";
        String secretKey = "secret-key-must-not-leak";
        int unavailablePort;
        try (ServerSocket socket = new ServerSocket(0)) {
            unavailablePort = socket.getLocalPort();
        }
        MinioClient minioClient = MinioClient.builder()
                .endpoint("http://127.0.0.1:" + unavailablePort)
                .credentials(accessKey, secretKey)
                .build();
        ObjectStorage storage = new MinioObjectStorage(minioClient, BUCKET);

        assertThatThrownBy(() -> storage.metadata(BUCKET, OBJECT_KEY))
                .isInstanceOfSatisfying(ObjectStorageException.class, exception -> {
                    assertThat(exception.code()).isEqualTo(ObjectStorageErrorCode.UNAVAILABLE);
                    assertThat(exception)
                            .hasMessage("对象存储服务不可用")
                            .hasNoCause();
                    assertThat(exception.toString())
                            .doesNotContain(accessKey)
                            .doesNotContain(secretKey);
                });
    }

    /**
     * 验证非法保存参数在调用 MinIO 前返回稳定请求错误。
     */
    @Test
    void rejectsInvalidSaveRequestBeforeCallingMinio() {
        MinioClient minioClient = mock(MinioClient.class);
        ObjectStorage storage = new MinioObjectStorage(minioClient, BUCKET);

        assertThatThrownBy(() -> storage.save(
                        OBJECT_KEY,
                        new ByteArrayInputStream(CONTENT),
                        -1,
                        CONTENT_TYPE))
                .isInstanceOfSatisfying(ObjectStorageException.class, exception -> {
                    assertThat(exception.code())
                            .isEqualTo(ObjectStorageErrorCode.INVALID_REQUEST);
                    assertThat(exception).hasMessage("对象存储请求无效");
                });
        verifyNoInteractions(minioClient);
    }

    /**
     * 验证上传源读取失败时返回稳定输入输出错误。
     */
    @Test
    void mapsSourceStreamFailureToIoError() throws Exception {
        MinioClient minioClient = mock(MinioClient.class);
        when(minioClient.putObject(any(PutObjectArgs.class))).thenAnswer(invocation -> {
            PutObjectArgs arguments = invocation.getArgument(0);
            arguments.stream().transferTo(new ByteArrayOutputStream());
            return writeResponse("unreachable");
        });
        InputStream brokenStream = new InputStream() {
            /**
             * 模拟上传源读取失败。
             *
             * @return 不会返回
             * @throws IOException 固定抛出读取失败
             */
            @Override
            public int read() throws IOException {
                throw new IOException("source path must not leak");
            }
        };
        ObjectStorage storage = new MinioObjectStorage(minioClient, BUCKET);

        assertThatThrownBy(() -> storage.save(OBJECT_KEY, brokenStream, 1, CONTENT_TYPE))
                .isInstanceOfSatisfying(ObjectStorageException.class, exception -> {
                    assertThat(exception.code()).isEqualTo(ObjectStorageErrorCode.IO_ERROR);
                    assertThat(exception)
                            .hasMessage("对象存储输入输出失败")
                            .hasNoCause();
                    assertThat(exception.toString()).doesNotContain("source path");
                });
    }

    /**
     * 验证打开成功后的流读取失败仍映射为统一对象存储异常。
     */
    @Test
    void mapsOpenedStreamReadFailureToIoError() throws Exception {
        MinioClient minioClient = mock(MinioClient.class);
        InputStream brokenStream = new InputStream() {
            /**
             * 模拟对象读取过程中断。
             *
             * @return 不会返回
             * @throws IOException 固定抛出读取失败
             */
            @Override
            public int read() throws IOException {
                throw new IOException("remote response must not leak");
            }
        };
        when(minioClient.getObject(any(GetObjectArgs.class)))
                .thenReturn(new GetObjectResponse(
                        Headers.EMPTY,
                        BUCKET,
                        null,
                        OBJECT_KEY,
                        brokenStream));
        ObjectStorage storage = new MinioObjectStorage(minioClient, BUCKET);

        InputStream opened = storage.open(BUCKET, OBJECT_KEY);

        assertThatThrownBy(opened::read)
                .isInstanceOfSatisfying(ObjectStorageException.class, exception -> {
                    assertThat(exception.code()).isEqualTo(ObjectStorageErrorCode.IO_ERROR);
                    assertThat(exception)
                            .hasMessage("对象存储输入输出失败")
                            .hasNoCause();
                    assertThat(exception.toString()).doesNotContain("remote response");
                });
    }

    /**
     * 创建固定写入响应。
     *
     * @param etag 对象 ETag
     * @return MinIO 写入响应
     */
    private ObjectWriteResponse writeResponse(String etag) {
        return new ObjectWriteResponse(
                Headers.EMPTY, BUCKET, null, OBJECT_KEY, etag, null);
    }

    /**
     * 创建固定元数据响应。
     *
     * @param etag 对象 ETag
     * @return MinIO 元数据响应
     */
    private StatObjectResponse statResponse(String etag) {
        StatObjectResponse response = mock(StatObjectResponse.class);
        when(response.etag()).thenReturn(etag);
        when(response.size()).thenReturn((long) CONTENT.length);
        when(response.contentType()).thenReturn(CONTENT_TYPE);
        return response;
    }

    private static final class OneShotInputStream extends InputStream {

        private final byte[] content;
        private final AtomicInteger position = new AtomicInteger();

        /**
         * 创建不可重置且禁止整块读取的测试输入流。
         *
         * @param content 测试内容
         */
        private OneShotInputStream(byte[] content) {
            this.content = content;
        }

        /**
         * 按单字节顺序读取内容。
         *
         * @return 当前字节，读完后返回 -1
         */
        @Override
        public int read() {
            int index = position.getAndIncrement();
            return index < content.length ? content[index] & 0xff : -1;
        }

        /**
         * 按小块读取内容，模拟不可回放的上传流。
         *
         * @param buffer 目标缓冲区
         * @param offset 写入起点
         * @param length 最大读取长度
         * @return 实际读取长度，读完后返回 -1
         */
        @Override
        public int read(byte[] buffer, int offset, int length) {
            int current = position.get();
            if (current >= content.length) {
                return -1;
            }
            int count = Math.min(Math.min(length, 3), content.length - current);
            System.arraycopy(content, current, buffer, offset, count);
            position.addAndGet(count);
            return count;
        }

        /**
         * 禁止调用整块读取方法，以暴露内存缓冲实现。
         *
         * @return 不会返回
         */
        @Override
        public byte[] readAllBytes() {
            throw new AssertionError("对象存储适配器不得调用 readAllBytes");
        }

        /**
         * 返回已经从原始流读取的字节数。
         *
         * @return 已读字节数
         */
        private int bytesRead() {
            return Math.min(position.get(), content.length);
        }

        /**
         * 明确声明测试流不支持标记。
         *
         * @return 固定返回 false
         */
        @Override
        public boolean markSupported() {
            return false;
        }

        /**
         * 禁止重置一次性输入流。
         */
        @Override
        public void reset() {
            throw new AssertionError("一次性输入流不得重置");
        }
    }
}
