package com.haozgpt.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haozgpt.storage.adapter.minio.MinioObjectStorage;
import com.haozgpt.storage.core.exception.ObjectStorageErrorCode;
import com.haozgpt.storage.core.exception.ObjectStorageException;
import com.haozgpt.storage.core.port.ObjectStorage;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@Testcontainers(disabledWithoutDocker = true)
class MinioObjectStorageContainerTest {

    private static final String ACCESS_KEY = "minioadmin";
    private static final String SECRET_KEY = "minioadmin123";
    private static final String BUCKET = "knowledge";

    @Container
    private static final GenericContainer<?> MINIO =
            new GenericContainer<>(DockerImageName.parse("minio/minio:RELEASE.2025-04-22T22-12-26Z"))
                    .withEnv("MINIO_ROOT_USER", ACCESS_KEY)
                    .withEnv("MINIO_ROOT_PASSWORD", SECRET_KEY)
                    .withCommand("server", "/data")
                    .withExposedPorts(9000);

    /**
     * 验证真实 MinIO 中的保存、读取、元数据和删除契约。
     */
    @Test
    void supportsRealMinioLifecycle() throws Exception {
        MinioClient minioClient = MinioClient.builder()
                .endpoint("http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000))
                .credentials(ACCESS_KEY, SECRET_KEY)
                .build();
        minioClient.makeBucket(MakeBucketArgs.builder().bucket(BUCKET).build());
        ObjectStorage storage = new MinioObjectStorage(minioClient, BUCKET);
        byte[] content = "真实 MinIO 对象".getBytes(StandardCharsets.UTF_8);
        String objectKey = "documents/contract.txt";

        var saved = storage.save(
                objectKey,
                new ByteArrayInputStream(content),
                content.length,
                "text/plain");
        byte[] opened;
        try (InputStream inputStream = storage.open(BUCKET, objectKey)) {
            opened = inputStream.readAllBytes();
        }

        assertThat(opened).isEqualTo(content);
        assertThat(storage.metadata(BUCKET, objectKey)).isEqualTo(saved);

        storage.delete(BUCKET, objectKey);

        assertThatThrownBy(() -> storage.metadata(BUCKET, objectKey))
                .isInstanceOfSatisfying(
                        ObjectStorageException.class,
                        exception -> assertThat(exception.code())
                                .isEqualTo(ObjectStorageErrorCode.NOT_FOUND));
    }
}
