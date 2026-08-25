package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.agent.repository.AgentMessageAttachmentRepository;
import com.haozgpt.module.agent.repository.AgentMessageAttachmentRepository.MessageAttachmentRecord;
import com.haozgpt.module.agent.speech.SpeechProcessingException;
import com.haozgpt.module.agent.speech.SpeechRecognitionAdapter;
import com.haozgpt.module.agent.speech.SpeechRecognitionAdapter.SpeechRecognitionRequest;
import com.haozgpt.module.agent.speech.SpeechRecognitionAdapter.SpeechRecognitionResult;
import com.haozgpt.module.agent.speech.SpeechSynthesisAdapter;
import com.haozgpt.module.agent.speech.SpeechSynthesisAdapter.SpeechSynthesisRequest;
import com.haozgpt.module.agent.speech.SpeechSynthesisAdapter.SpeechSynthesisResult;
import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.module.system.api.ExternalServiceConfigurationApi;
import com.haozgpt.module.system.api.ExternalServiceConfigurationSnapshot;
import com.haozgpt.module.system.api.ExternalServiceRuntimeConfiguration;
import com.haozgpt.storage.core.model.StorageType;
import com.haozgpt.storage.core.model.StoredObject;
import com.haozgpt.storage.core.port.ObjectStorage;
import com.haozgpt.web.error.HaozGptProblemException;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.mock.web.MockMultipartFile;

class SpeechMessageAttachmentServiceTest {

    @Mock
    private ExternalServiceConfigurationApi configurationApi;

    @Mock
    private SpeechRecognitionAdapter recognitionAdapter;

    @Mock
    private SpeechSynthesisAdapter synthesisAdapter;

    @Mock
    private ObjectStorage objectStorage;

    @Mock
    private AgentMessageAttachmentRepository repository;

    @Mock
    private CurrentAdministratorApi currentAdministratorApi;

    private SpeechMessageAttachmentService service;

    /**
     * 创建语音附件服务和编译期通用适配器。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        when(recognitionAdapter.providerCode()).thenReturn("GENERIC_HTTP");
        when(synthesisAdapter.providerCode()).thenReturn("GENERIC_HTTP");
        service = new SpeechMessageAttachmentService(
                configurationApi,
                List.of(recognitionAdapter),
                List.of(synthesisAdapter),
                objectStorage,
                repository,
                currentAdministratorApi);
    }

    /**
     * 验证 ASR 成功后保存原音频，并把安全文件名和规范媒体类型传给适配器。
     */
    @Test
    void recognizesAndStoresAudioBeforeBindingUserMessage() {
        byte[] audio = "voice-content".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        MockMultipartFile upload = new MockMultipartFile(
                "audio",
                "../question.webm",
                "audio/webm; codecs=opus",
                audio);
        ExternalServiceRuntimeConfiguration runtime = runtime(7L, "ASR");
        when(configurationApi.listEnabled("ASR"))
                .thenReturn(List.of(snapshot(7L, "ASR")));
        when(configurationApi.resolveRuntime(7L, "ASR")).thenReturn(runtime);
        when(recognitionAdapter.recognize(any()))
                .thenReturn(new SpeechRecognitionResult("  如何退款？  ", 1300L));
        StoredObject storedObject = storedObject(
                "agent-audio/input/question.webm",
                "audio/webm",
                audio.length);
        when(objectStorage.save(
                        any(),
                        any(InputStream.class),
                        eq((long) audio.length),
                        eq("audio/webm")))
                .thenReturn(storedObject);
        when(repository.createAvailable(
                        81L,
                        "USER",
                        "AUDIO_INPUT",
                        storedObject,
                        7L,
                        "如何退款？",
                        1300L))
                .thenReturn(91L);

        var prepared = service.prepareAudioInput(upload);
        long attachmentId = service.bindAudioInput(81L, prepared);

        assertThat(prepared.transcript()).isEqualTo("如何退款？");
        assertThat(prepared.storedObject()).isEqualTo(storedObject);
        assertThat(attachmentId).isEqualTo(91L);
        ArgumentCaptor<SpeechRecognitionRequest> requestCaptor =
                ArgumentCaptor.forClass(SpeechRecognitionRequest.class);
        verify(recognitionAdapter).recognize(requestCaptor.capture());
        assertThat(requestCaptor.getValue().fileName()).isEqualTo("question.webm");
        assertThat(requestCaptor.getValue().contentType()).isEqualTo("audio/webm");
        assertThat(requestCaptor.getValue().audio()).containsExactly(audio);
    }

    /**
     * 验证 ASR 失败时不会保存对象或创建附件。
     */
    @Test
    void doesNotStoreAudioWhenRecognitionFails() {
        MockMultipartFile upload = new MockMultipartFile(
                "audio",
                "question.webm",
                "audio/webm",
                "voice".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        when(configurationApi.listEnabled("ASR"))
                .thenReturn(List.of(snapshot(7L, "ASR")));
        when(configurationApi.resolveRuntime(7L, "ASR"))
                .thenReturn(runtime(7L, "ASR"));
        when(recognitionAdapter.recognize(any()))
                .thenThrow(new SpeechProcessingException(
                        "语音识别失败",
                        new IllegalStateException("provider detail")));

        assertThatThrownBy(() -> service.prepareAudioInput(upload))
                .isInstanceOf(HaozGptProblemException.class)
                .extracting(exception ->
                        ((HaozGptProblemException) exception).type())
                .isEqualTo("speech-recognition-failed");

        verify(objectStorage, never()).save(
                any(),
                any(InputStream.class),
                anyLong(),
                any());
        verify(repository, never()).createAvailable(
                anyLong(),
                any(),
                any(),
                any(),
                anyLong(),
                any(),
                any());
    }

    /**
     * 验证 TTS 成功后保存音频并绑定到助手消息。
     */
    @Test
    void synthesizesAndBindsAssistantAudio() {
        byte[] audio = "assistant-audio".getBytes(
                java.nio.charset.StandardCharsets.UTF_8);
        when(configurationApi.listEnabled("TTS"))
                .thenReturn(List.of(snapshot(8L, "TTS")));
        when(configurationApi.resolveRuntime(8L, "TTS"))
                .thenReturn(runtime(8L, "TTS"));
        when(synthesisAdapter.synthesize(any()))
                .thenReturn(new SpeechSynthesisResult(audio, "audio/mpeg", 900L));
        StoredObject storedObject = storedObject(
                "agent-audio/output/answer.mp3",
                "audio/mpeg",
                audio.length);
        when(objectStorage.save(
                        any(),
                        any(InputStream.class),
                        eq((long) audio.length),
                        eq("audio/mpeg")))
                .thenReturn(storedObject);

        service.createAssistantAudio(82L, "退款会在三个工作日内完成");

        ArgumentCaptor<SpeechSynthesisRequest> requestCaptor =
                ArgumentCaptor.forClass(SpeechSynthesisRequest.class);
        verify(synthesisAdapter).synthesize(requestCaptor.capture());
        assertThat(requestCaptor.getValue().text())
                .isEqualTo("退款会在三个工作日内完成");
        verify(repository).createAvailable(
                82L,
                "ASSISTANT",
                "AUDIO_OUTPUT",
                storedObject,
                8L,
                null,
                900L);
    }

    /**
     * 验证音频对象保存后附件落库失败时会删除对象并记录脱敏失败。
     */
    @Test
    void deletesSynthesizedObjectWhenAttachmentBindingFails() {
        byte[] audio = "assistant-audio".getBytes(
                java.nio.charset.StandardCharsets.UTF_8);
        when(configurationApi.listEnabled("TTS"))
                .thenReturn(List.of(snapshot(8L, "TTS")));
        when(configurationApi.resolveRuntime(8L, "TTS"))
                .thenReturn(runtime(8L, "TTS"));
        when(synthesisAdapter.synthesize(any()))
                .thenReturn(new SpeechSynthesisResult(audio, "audio/mpeg", null));
        StoredObject storedObject = storedObject(
                "agent-audio/output/answer.mp3",
                "audio/mpeg",
                audio.length);
        when(objectStorage.save(
                        any(),
                        any(InputStream.class),
                        eq((long) audio.length),
                        eq("audio/mpeg")))
                .thenReturn(storedObject);
        when(repository.createAvailable(
                        82L,
                        "ASSISTANT",
                        "AUDIO_OUTPUT",
                        storedObject,
                        8L,
                        null,
                        null))
                .thenThrow(new IllegalStateException("database unavailable"));

        assertThatThrownBy(
                        () -> service.createAssistantAudio(82L, "退款说明"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("database unavailable");

        verify(objectStorage).delete(
                storedObject.bucket(),
                storedObject.objectKey());
        verify(repository).createFailedOutput(82L, 8L, "语音合成失败");
    }

    /**
     * 验证只有当前管理员拥有的门户会话附件可以打开。
     */
    @Test
    void opensOnlyOwnedPortalAudio() {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-21T08:00:00Z");
        MessageAttachmentRecord attachment = new MessageAttachmentRecord(
                91L,
                82L,
                "AUDIO_OUTPUT",
                "AVAILABLE",
                "MINIO",
                "haozgpt",
                "agent-audio/output/answer.mp3",
                "audio/mpeg",
                15L,
                900L,
                8L,
                null,
                null,
                now,
                now);
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(5L);
        when(repository.findOwnedPortalAttachment(91L, 31L, 5L))
                .thenReturn(Optional.of(attachment));
        ByteArrayInputStream inputStream =
                new ByteArrayInputStream("audio".getBytes(
                        java.nio.charset.StandardCharsets.UTF_8));
        when(objectStorage.open("haozgpt", "agent-audio/output/answer.mp3"))
                .thenReturn(inputStream);

        var download = service.openPortalAudio(31L, 91L);

        assertThat(download.contentType()).isEqualTo("audio/mpeg");
        assertThat(download.contentSize()).isEqualTo(15L);
        assertThat(download.inputStream()).isSameAs(inputStream);

        when(repository.findOwnedPortalAttachment(92L, 31L, 5L))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.openPortalAudio(31L, 92L))
                .isInstanceOf(HaozGptProblemException.class)
                .extracting(exception ->
                        ((HaozGptProblemException) exception).status().value())
                .isEqualTo(404);
    }

    /**
     * 创建不含敏感值的配置快照。
     *
     * @param id 配置主键
     * @param serviceType 服务类型
     * @return 配置快照
     */
    private ExternalServiceConfigurationSnapshot snapshot(
            long id,
            String serviceType) {
        return new ExternalServiceConfigurationSnapshot(
                id,
                serviceType + " 配置",
                serviceType,
                "GENERIC_HTTP",
                "https://speech.example.com",
                1,
                Map.of());
    }

    /**
     * 创建适配器运行配置。
     *
     * @param id 配置主键
     * @param serviceType 服务类型
     * @return 运行配置
     */
    private ExternalServiceRuntimeConfiguration runtime(
            long id,
            String serviceType) {
        return new ExternalServiceRuntimeConfiguration(
                id,
                serviceType,
                "GENERIC_HTTP",
                "https://speech.example.com",
                1,
                Map.of(),
                "test-token");
    }

    /**
     * 创建对象存储返回值。
     *
     * @param objectKey 对象键
     * @param contentType 媒体类型
     * @param size 字节数
     * @return 对象元数据
     */
    private StoredObject storedObject(
            String objectKey,
            String contentType,
            long size) {
        return new StoredObject(
                StorageType.MINIO,
                "haozgpt",
                objectKey,
                contentType,
                size,
                "etag");
    }
}
