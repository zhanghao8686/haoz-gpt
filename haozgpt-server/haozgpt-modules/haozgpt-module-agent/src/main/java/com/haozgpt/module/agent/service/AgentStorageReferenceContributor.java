package com.haozgpt.module.agent.service;

import com.haozgpt.module.agent.repository.AgentMessageAttachmentRepository;
import com.haozgpt.module.agent.repository.AgentRepository;
import com.haozgpt.module.system.api.StorageReferenceContributor;
import com.haozgpt.module.system.api.StorageReferenceContributor.StorageReference;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 向 System 贡献 Agent 当前有效的对象存储引用。
 */
@Component
public class AgentStorageReferenceContributor
        implements StorageReferenceContributor {

    private final AgentRepository agentRepository;
    private final AgentMessageAttachmentRepository attachmentRepository;

    /**
     * 创建 Agent 对象引用贡献者。
     *
     * @param agentRepository Agent 仓储
     * @param attachmentRepository 消息附件仓储
     */
    public AgentStorageReferenceContributor(
            AgentRepository agentRepository,
            AgentMessageAttachmentRepository attachmentRepository) {
        this.agentRepository = agentRepository;
        this.attachmentRepository = attachmentRepository;
    }

    /**
     * 返回 Agent 头像和可用语音附件的对象引用快照。
     *
     * @return Agent 对象引用
     */
    @Override
    public List<StorageReference> currentReferences() {
        List<StorageReference> references = new ArrayList<>();
        agentRepository.findAvatarStorageReferences().forEach(reference ->
                references.add(new StorageReference(
                        "AGENT",
                        "AGENT_DEFINITION_AVATAR",
                        Long.toString(reference.agentId()),
                        reference.storageType(),
                        reference.bucket(),
                        reference.objectKey(),
                        null)));
        attachmentRepository.findAvailableStorageReferences()
                .forEach(reference -> references.add(new StorageReference(
                        "AGENT",
                        "AGENT_MESSAGE_ATTACHMENT",
                        Long.toString(reference.attachmentId()),
                        reference.storageType(),
                        reference.bucket(),
                        reference.objectKey(),
                        reference.contentSize())));
        return List.copyOf(references);
    }
}
