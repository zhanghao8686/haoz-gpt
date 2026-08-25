package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.haozgpt.module.agent.repository.AgentMessageAttachmentRepository;
import com.haozgpt.module.agent.repository.AgentMessageAttachmentRepository.AttachmentStorageReference;
import com.haozgpt.module.agent.repository.AgentRepository;
import com.haozgpt.module.agent.repository.AgentRepository.AgentAvatarStorageReference;
import java.util.List;
import org.junit.jupiter.api.Test;

class AgentStorageReferenceContributorTest {

    /**
     * 验证 Agent 贡献者合并头像和可用语音附件并保留资源身份。
     */
    @Test
    void contributesAgentAvatarAndAudioReferences() {
        AgentRepository agentRepository = mock(AgentRepository.class);
        AgentMessageAttachmentRepository attachmentRepository =
                mock(AgentMessageAttachmentRepository.class);
        when(agentRepository.findAvatarStorageReferences()).thenReturn(List.of(
                new AgentAvatarStorageReference(
                        3L,
                        "MINIO",
                        "agent-assets",
                        "avatars/3.png")));
        when(attachmentRepository.findAvailableStorageReferences())
                .thenReturn(List.of(new AttachmentStorageReference(
                        8L,
                        "MINIO",
                        "agent-assets",
                        "audio/8.mp3",
                        18L)));

        var references = new AgentStorageReferenceContributor(
                        agentRepository,
                        attachmentRepository)
                .currentReferences();

        assertThat(references)
                .extracting(reference ->
                        reference.module()
                                + "/"
                                + reference.resourceType()
                                + "/"
                                + reference.resourceId())
                .containsExactly(
                        "AGENT/AGENT_DEFINITION_AVATAR/3",
                        "AGENT/AGENT_MESSAGE_ATTACHMENT/8");
        assertThat(references.get(1).size()).isEqualTo(18L);
    }
}
