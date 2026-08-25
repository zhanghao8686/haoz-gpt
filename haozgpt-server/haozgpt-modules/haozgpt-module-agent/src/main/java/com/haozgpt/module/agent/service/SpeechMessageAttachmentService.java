package com.haozgpt.module.agent.service;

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
import com.haozgpt.storage.core.model.StoredObject;
import com.haozgpt.storage.core.port.ObjectStorage;
import com.haozgpt.web.error.HaozGptProblemException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * 识别、保存、绑定并按权限读取消息语音附件。
 */
@Service
public class SpeechMessageAttachmentService {

    private static final int DEFAULT_MAX_INPUT_BYTES = 10 * 1024 * 1024;
    private static final int ABSOLUTE_MAX_INPUT_BYTES = 25 * 1024 * 1024;
    private static final int MAX_TRANSCRIPT_CHARACTERS = 20_000;
    private static final Set<String> DEFAULT_INPUT_CONTENT_TYPES = Set.of(
            "audio/webm",
            "audio/wav",
            "audio/mpeg",
            "audio/mp4",
            "audio/ogg");
    private static final Logger LOGGER =
            LoggerFactory.getLogger(SpeechMessageAttachmentService.class);

    private final ExternalServiceConfigurationApi configurationApi;
    private final Map<String, SpeechRecognitionAdapter> recognitionAdapters;
    private final Map<String, SpeechSynthesisAdapter> synthesisAdapters;
    private final ObjectStorage objectStorage;
    private final AgentMessageAttachmentRepository repository;
    private final CurrentAdministratorApi currentAdministratorApi;

    /**
     * 创建语音消息附件服务。
     *
     * @param configurationApi 外部服务配置接口
     * @param recognitionAdapters ASR 适配器
     * @param synthesisAdapters TTS 适配器
     * @param objectStorage 对象存储
     * @param repository 消息附件仓储
     * @param currentAdministratorApi 当前管理员接口
     */
    public SpeechMessageAttachmentService(
            ExternalServiceConfigurationApi configurationApi,
            List<SpeechRecognitionAdapter> recognitionAdapters,
            List<SpeechSynthesisAdapter> synthesisAdapters,
            ObjectStorage objectStorage,
            AgentMessageAttachmentRepository repository,
            CurrentAdministratorApi currentAdministratorApi) {
        this.configurationApi = configurationApi;
        this.recognitionAdapters = adaptersByProvider(
                recognitionAdapters,
                SpeechRecognitionAdapter::providerCode);
        this.synthesisAdapters = adaptersByProvider(
                synthesisAdapters,
                SpeechSynthesisAdapter::providerCode);
        this.objectStorage = objectStorage;
        this.repository = repository;
        this.currentAdministratorApi = currentAdministratorApi;
    }

    /**
     * 在创建用户消息前完成 ASR，并把原始音频保存为待绑定对象。
     *
     * @param audioFile 上传音频
     * @return 已识别且已保存的音频
     */
    public PreparedAudioInput prepareAudioInput(MultipartFile audioFile) {
        ExternalServiceRuntimeConfiguration configuration =
                resolveRequiredRuntime("ASR");
        int maxFileBytes = intSetting(
                configuration.config(),
                "maxFileBytes",
                DEFAULT_MAX_INPUT_BYTES,
                ABSOLUTE_MAX_INPUT_BYTES);
        String contentType = normalizeContentType(
                audioFile == null ? null : audioFile.getContentType());
        Set<String> allowedContentTypes = stringSet(
                configuration.config(),
                "allowedContentTypes",
                DEFAULT_INPUT_CONTENT_TYPES);
        if (audioFile == null
                || audioFile.isEmpty()
                || audioFile.getSize() <= 0
                || audioFile.getSize() > maxFileBytes
                || !allowedContentTypes.contains(contentType)) {
            throw invalidAudio("音频文件为空、类型不受支持或超过大小限制");
        }
        byte[] audioBytes = readUpload(audioFile, maxFileBytes);
        SpeechRecognitionAdapter adapter = requireAdapter(
                recognitionAdapters,
                configuration.providerCode(),
                "ASR");
        SpeechRecognitionResult recognition;
        try {
            recognition = adapter.recognize(new SpeechRecognitionRequest(
                    safeFileName(audioFile.getOriginalFilename()),
                    contentType,
                    audioBytes,
                    configuration));
        } catch (SpeechProcessingException exception) {
            throw speechUnavailable(
                    "speech-recognition-failed",
                    "语音识别失败",
                    "语音识别服务暂时不可用，请稍后重试");
        }
        String transcript = recognition.transcript() == null
                ? ""
                : recognition.transcript().trim();
        if (transcript.isEmpty()
                || transcript.length() > MAX_TRANSCRIPT_CHARACTERS) {
            throw speechUnavailable(
                    "speech-recognition-empty",
                    "语音识别失败",
                    "没有识别到可发送的语音内容");
        }
        StoredObject storedObject = objectStorage.save(
                objectKey("input", contentType),
                new ByteArrayInputStream(audioBytes),
                audioBytes.length,
                contentType);
        return new PreparedAudioInput(
                storedObject,
                configuration.id(),
                transcript,
                recognition.durationMs());
    }

    /**
     * 把已经识别和保存的输入音频绑定到用户消息。
     *
     * @param messageId 用户消息主键
     * @param preparedAudioInput 待绑定音频
     * @return 附件主键
     */
    public long bindAudioInput(
            long messageId,
            PreparedAudioInput preparedAudioInput) {
        return repository.createAvailable(
                messageId,
                "USER",
                "AUDIO_INPUT",
                preparedAudioInput.storedObject(),
                preparedAudioInput.externalServiceConfigurationId(),
                preparedAudioInput.transcript(),
                preparedAudioInput.durationMs());
    }

    /**
     * 删除未能绑定消息的输入音频对象。
     *
     * @param preparedAudioInput 待清理音频
     */
    public void discardAudioInput(PreparedAudioInput preparedAudioInput) {
        if (preparedAudioInput == null) {
            return;
        }
        StoredObject storedObject = preparedAudioInput.storedObject();
        try {
            objectStorage.delete(storedObject.bucket(), storedObject.objectKey());
        } catch (RuntimeException exception) {
            LOGGER.warn(
                    "清理未绑定语音输入对象失败，bucket={}，objectKey={}",
                    storedObject.bucket(),
                    storedObject.objectKey(),
                    exception);
        }
    }

    /**
     * 使用首个已启用 TTS 配置生成助手音频并绑定消息。
     *
     * @param messageId 助手消息主键
     * @param text 最终文本回答
     */
    public void createAssistantAudio(long messageId, String text) {
        List<ExternalServiceConfigurationSnapshot> enabled =
                configurationApi.listEnabled("TTS");
        if (enabled.isEmpty()) {
            return;
        }
        ExternalServiceRuntimeConfiguration configuration =
                configurationApi.resolveRuntime(enabled.getFirst().id(), "TTS");
        SpeechSynthesisAdapter adapter = requireAdapter(
                synthesisAdapters,
                configuration.providerCode(),
                "TTS");
        StoredObject storedObject = null;
        try {
            SpeechSynthesisResult synthesis = adapter.synthesize(
                    new SpeechSynthesisRequest(text, configuration));
            byte[] audio = synthesis.audio();
            if (audio == null || audio.length == 0) {
                throw new SpeechProcessingException(
                        "语音合成失败",
                        new IllegalStateException("empty audio"));
            }
            String contentType = normalizeContentType(synthesis.contentType());
            storedObject = objectStorage.save(
                    objectKey("output", contentType),
                    new ByteArrayInputStream(audio),
                    audio.length,
                    contentType);
            repository.createAvailable(
                    messageId,
                    "ASSISTANT",
                    "AUDIO_OUTPUT",
                    storedObject,
                    configuration.id(),
                    null,
                    synthesis.durationMs());
        } catch (RuntimeException exception) {
            deleteQuietly(storedObject);
            repository.createFailedOutput(
                    messageId,
                    configuration.id(),
                    "语音合成失败");
            throw exception;
        }
    }

    /**
     * 批量查询消息可展示的音频附件。
     *
     * @param messageIds 消息主键
     * @return 可用附件
     */
    public List<MessageAttachmentRecord> listAvailable(
            Collection<Long> messageIds) {
        return repository.findAvailableByMessageIds(messageIds);
    }

    /**
     * 打开当前管理员拥有的门户音频附件。
     *
     * @param conversationId 会话主键
     * @param attachmentId 附件主键
     * @return 音频下载内容
     */
    public AudioDownload openPortalAudio(
            long conversationId,
            long attachmentId) {
        long ownerUserId = currentAdministratorApi.currentAdministratorId();
        MessageAttachmentRecord attachment =
                repository.findOwnedPortalAttachment(
                                attachmentId,
                                conversationId,
                                ownerUserId)
                        .orElseThrow(() -> new HaozGptProblemException(
                                HttpStatus.NOT_FOUND,
                                "voice-attachment-not-found",
                                "语音附件不存在",
                                "语音附件不存在或无权访问"));
        return new AudioDownload(
                attachment.contentType(),
                attachment.contentSize() == null ? 0L : attachment.contentSize(),
                objectStorage.open(
                        attachment.bucket(),
                        attachment.objectKey()));
    }

    /**
     * 按供应商编码整理适配器，并拒绝重复注册。
     *
     * @param adapters 适配器列表
     * @param providerFunction 供应商编码读取函数
     * @param <T> 适配器类型
     * @return 供应商到适配器映射
     */
    private <T> Map<String, T> adaptersByProvider(
            List<T> adapters,
            Function<T, String> providerFunction) {
        return adapters.stream().collect(Collectors.toUnmodifiableMap(
                adapter -> providerFunction.apply(adapter)
                        .trim()
                        .toUpperCase(Locale.ROOT),
                Function.identity()));
    }

    /**
     * 查询指定类型的首个已启用运行配置。
     *
     * @param serviceType 服务类型
     * @return 运行配置
     */
    private ExternalServiceRuntimeConfiguration resolveRequiredRuntime(
            String serviceType) {
        List<ExternalServiceConfigurationSnapshot> enabled =
                configurationApi.listEnabled(serviceType);
        if (enabled.isEmpty()) {
            throw new HaozGptProblemException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "speech-service-unavailable",
                    "语音服务不可用",
                    "管理员尚未启用可用的 " + serviceType + " 配置");
        }
        return configurationApi.resolveRuntime(
                enabled.getFirst().id(),
                serviceType);
    }

    /**
     * 按供应商编码选择已注册适配器。
     *
     * @param adapters 适配器映射
     * @param providerCode 供应商编码
     * @param serviceType 服务类型
     * @param <T> 适配器类型
     * @return 已注册适配器
     */
    private <T> T requireAdapter(
            Map<String, T> adapters,
            String providerCode,
            String serviceType) {
        T adapter = adapters.get(providerCode);
        if (adapter == null) {
            throw new IllegalStateException(
                    serviceType + " 供应商适配器未注册");
        }
        return adapter;
    }

    /**
     * 有界读取上传音频。
     *
     * @param audioFile 上传文件
     * @param maxFileBytes 最大字节数
     * @return 音频字节
     */
    private byte[] readUpload(
            MultipartFile audioFile,
            int maxFileBytes) {
        try (InputStream inputStream = audioFile.getInputStream()) {
            ByteArrayOutputStream output = new ByteArrayOutputStream(
                    Math.min(maxFileBytes, 8192));
            byte[] buffer = new byte[8192];
            int total = 0;
            int count;
            while ((count = inputStream.read(buffer)) >= 0) {
                total += count;
                if (total > maxFileBytes) {
                    throw invalidAudio("音频文件超过大小限制");
                }
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        } catch (IOException exception) {
            throw invalidAudio("音频文件读取失败");
        }
    }

    /**
     * 读取受绝对上限保护的文件大小设置。
     *
     * @param config 非敏感配置
     * @param key 设置名
     * @param fallback 默认值
     * @param maximum 绝对上限
     * @return 文件大小限制
     */
    private int intSetting(
            Map<String, Object> config,
            String key,
            int fallback,
            int maximum) {
        Object value = config.get(key);
        if (!(value instanceof Number number)) {
            return fallback;
        }
        return Math.max(1, Math.min(maximum, number.intValue()));
    }

    /**
     * 读取规范化的媒体类型白名单。
     *
     * @param config 非敏感配置
     * @param key 设置名
     * @param fallback 默认值
     * @return 媒体类型白名单
     */
    private Set<String> stringSet(
            Map<String, Object> config,
            String key,
            Set<String> fallback) {
        Object value = config.get(key);
        if (!(value instanceof List<?> values)) {
            return fallback;
        }
        Set<String> result = values.stream()
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .map(this::normalizeContentType)
                .filter(item -> !item.isBlank())
                .collect(Collectors.toUnmodifiableSet());
        return result.isEmpty() ? fallback : result;
    }

    /**
     * 去除媒体类型参数并转换为小写。
     *
     * @param contentType 原始媒体类型
     * @return 基础媒体类型
     */
    private String normalizeContentType(String contentType) {
        if (contentType == null) {
            return "";
        }
        int parameterIndex = contentType.indexOf(';');
        String baseType = parameterIndex < 0
                ? contentType
                : contentType.substring(0, parameterIndex);
        return baseType.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 返回不包含路径的安全文件名。
     *
     * @param originalFileName 原始文件名
     * @return 安全文件名
     */
    private String safeFileName(String originalFileName) {
        if (originalFileName == null || originalFileName.isBlank()) {
            return "voice";
        }
        String normalized = originalFileName.replace('\\', '/');
        int separatorIndex = normalized.lastIndexOf('/');
        String fileName = separatorIndex < 0
                ? normalized
                : normalized.substring(separatorIndex + 1);
        return fileName.isBlank() ? "voice" : fileName;
    }

    /**
     * 生成不可预测且按输入输出分区的对象键。
     *
     * @param direction 输入或输出目录
     * @param contentType 音频类型
     * @return 对象键
     */
    private String objectKey(String direction, String contentType) {
        return "agent-audio/"
                + direction
                + "/"
                + UUID.randomUUID()
                + extension(contentType);
    }

    /**
     * 按媒体类型选择安全扩展名。
     *
     * @param contentType 音频类型
     * @return 文件扩展名
     */
    private String extension(String contentType) {
        return switch (contentType) {
            case "audio/webm" -> ".webm";
            case "audio/wav" -> ".wav";
            case "audio/mpeg" -> ".mp3";
            case "audio/mp4" -> ".m4a";
            case "audio/ogg" -> ".ogg";
            default -> ".audio";
        };
    }

    /**
     * 尽力删除已经保存但未能绑定的对象。
     *
     * @param storedObject 已保存对象
     */
    private void deleteQuietly(StoredObject storedObject) {
        if (storedObject == null) {
            return;
        }
        try {
            objectStorage.delete(storedObject.bucket(), storedObject.objectKey());
        } catch (RuntimeException exception) {
            LOGGER.warn(
                    "清理未绑定语音输出对象失败，bucket={}，objectKey={}",
                    storedObject.bucket(),
                    storedObject.objectKey(),
                    exception);
        }
    }

    /**
     * 创建音频输入校验错误。
     *
     * @param detail 错误详情
     * @return Problem Details 异常
     */
    private HaozGptProblemException invalidAudio(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "invalid-audio-input",
                "音频文件不可用",
                detail);
    }

    /**
     * 创建外部语音服务失败错误。
     *
     * @param code 稳定错误码
     * @param title 错误标题
     * @param detail 安全错误详情
     * @return Problem Details 异常
     */
    private HaozGptProblemException speechUnavailable(
            String code,
            String title,
            String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_GATEWAY,
                code,
                title,
                detail);
    }

    public record PreparedAudioInput(
            StoredObject storedObject,
            long externalServiceConfigurationId,
            String transcript,
            Long durationMs) {
    }

    public record AudioDownload(
            String contentType,
            long contentSize,
            InputStream inputStream) {
    }
}
