package com.haozgpt.module.agent.controller;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.agent.service.PortalConversationService;
import com.haozgpt.module.agent.service.SpeechMessageAttachmentService.AudioDownload;
import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import com.haozgpt.web.filter.HaozGptRequestIdFilter;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class PortalConversationControllerTest {

    @Mock
    private PortalConversationService conversationService;

    private MockMvc mockMvc;

    /**
     * 创建门户会话接口的 MVC 测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new PortalConversationController(conversationService))
                .setControllerAdvice(new HaozGptProblemDetailsHandler())
                .addFilters(new HaozGptRequestIdFilter())
                .build();
    }

    /**
     * 验证语音运行入口只接受 multipart 音频并透传请求标识。
     */
    @Test
    void startsVoiceRunFromMultipartAudio() throws Exception {
        MockMultipartFile audio = new MockMultipartFile(
                "audio",
                "question.webm",
                "audio/webm",
                "voice".getBytes(StandardCharsets.UTF_8));
        when(conversationService.startVoiceRun(31L, audio, "request-voice"))
                .thenReturn(new SseEmitter());

        mockMvc.perform(multipart(
                                "/api/admin/v1/portal/conversations/31/voice-runs")
                        .file(audio)
                        .header(
                                HaozGptRequestIdFilter.REQUEST_ID_HEADER,
                                "request-voice"))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted());

        verify(conversationService)
                .startVoiceRun(31L, audio, "request-voice");
    }

    /**
     * 验证音频下载响应禁用缓存并保持受控媒体类型和内容长度。
     */
    @Test
    void downloadsOwnedAudioWithNoStoreHeaders() throws Exception {
        byte[] audio = "mp3".getBytes(StandardCharsets.UTF_8);
        when(conversationService.openAudioAttachment(31L, 91L))
                .thenReturn(new AudioDownload(
                        "audio/mpeg",
                        audio.length,
                        new ByteArrayInputStream(audio)));

        mockMvc.perform(get(
                                "/api/admin/v1/portal/conversations/31"
                                        + "/attachments/91"))
                .andExpect(status().isOk())
                .andExpect(header().string(
                        "Cache-Control",
                        CacheControl.noStore().getHeaderValue()))
                .andExpect(content().contentTypeCompatibleWith(
                        MediaType.parseMediaType("audio/mpeg")))
                .andExpect(content().bytes(audio));

        verify(conversationService).openAudioAttachment(31L, 91L);
    }
}
