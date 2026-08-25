package com.haozgpt.module.system.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.haozgpt.module.system.repository.OperationTaskRepository;
import com.haozgpt.module.system.repository.StorageGovernanceRepository;
import com.haozgpt.storage.core.port.ObjectStorage;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.ObjectMapper;

class StorageGovernanceWorkerConfigurationTest {

    private final ApplicationContextRunner contextRunner =
            new ApplicationContextRunner()
                    .withBean(
                            StorageGovernanceRepository.class,
                            () -> mock(StorageGovernanceRepository.class))
                    .withBean(
                            OperationTaskRepository.class,
                            () -> mock(OperationTaskRepository.class))
                    .withBean(
                            ObjectStorage.class,
                            () -> mock(ObjectStorage.class))
                    .withBean(ObjectMapper.class, ObjectMapper::new)
                    .withUserConfiguration(StorageGovernanceWorker.class);

    /**
     * 验证未配置开关时默认装配存储治理 Worker。
     */
    @Test
    void enablesWorkerByDefault() {
        contextRunner.run(context ->
                assertThat(context)
                        .hasSingleBean(StorageGovernanceWorker.class));
    }

    /**
     * 验证运维人员可通过显式配置关闭存储治理 Worker。
     */
    @Test
    void allowsWorkerToBeDisabledExplicitly() {
        contextRunner
                .withPropertyValues(
                        "haozgpt.storage-governance.worker-enabled=false")
                .run(context -> assertThat(context)
                        .doesNotHaveBean(StorageGovernanceWorker.class));
    }
}
