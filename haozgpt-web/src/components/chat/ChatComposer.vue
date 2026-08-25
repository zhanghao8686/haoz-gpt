<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { CircleStop, Mic, MicOff, Send, Upload } from '@lucide/vue'

const props = defineProps<{
  running: boolean
  disabled?: boolean
  placeholder?: string
  voiceEnabled?: boolean
  voiceBusy?: boolean
}>()

const message = defineModel<string>({ default: '' })
const emit = defineEmits<{
  send: [message: string]
  stop: []
  voice: [file: File]
}>()
const fileInput = ref<HTMLInputElement>()
const isRecording = ref(false)
const voiceError = ref('')
let mediaRecorder: MediaRecorder | undefined
let mediaStream: MediaStream | undefined
let recordedChunks: Blob[] = []

const canSend = computed(() =>
  !props.running && !props.disabled && Boolean(message.value.trim()))

/**
 * 提交当前输入消息。
 */
function submit(): void {
  const value = message.value.trim()
  if (!canSend.value || !value) {
    return
  }
  emit('send', value)
  message.value = ''
}

/**
 * 打开本地音频文件选择器。
 */
function openVoiceFile(): void {
  if (!props.running && !props.disabled && !props.voiceBusy) {
    fileInput.value?.click()
  }
}

/**
 * 发送用户选择的一份音频文件。
 *
 * @param event 文件输入事件
 */
function selectVoiceFile(event: Event): void {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (file) {
    voiceError.value = ''
    emit('voice', file)
  }
}

/**
 * 停止麦克风轨道并释放浏览器资源。
 */
function stopMediaTracks(): void {
  mediaStream?.getTracks().forEach(track => track.stop())
  mediaStream = undefined
}

/**
 * 开始或结束一次浏览器录音。
 */
async function toggleRecording(): Promise<void> {
  if (isRecording.value) {
    mediaRecorder?.stop()
    return
  }
  if (
    props.running
    || props.disabled
    || props.voiceBusy
    || !navigator.mediaDevices?.getUserMedia
    || typeof MediaRecorder === 'undefined'
  ) {
    voiceError.value = '当前浏览器无法使用麦克风录音'
    return
  }
  voiceError.value = ''
  try {
    mediaStream = await navigator.mediaDevices.getUserMedia({ audio: true })
    const mimeType = MediaRecorder.isTypeSupported('audio/webm')
      ? 'audio/webm'
      : ''
    mediaRecorder = new MediaRecorder(
      mediaStream,
      mimeType ? { mimeType } : undefined,
    )
    recordedChunks = []
    mediaRecorder.ondataavailable = event => {
      if (event.data.size > 0) {
        recordedChunks.push(event.data)
      }
    }
    mediaRecorder.onstop = () => {
      const type = mediaRecorder?.mimeType || 'audio/webm'
      const file = new File(
        recordedChunks,
        `voice-${Date.now()}.${type === 'audio/webm' ? 'webm' : 'audio'}`,
        { type },
      )
      isRecording.value = false
      stopMediaTracks()
      if (file.size > 0) {
        emit('voice', file)
      }
    }
    mediaRecorder.start()
    isRecording.value = true
  } catch {
    voiceError.value = '无法访问麦克风，请检查浏览器权限'
    isRecording.value = false
    stopMediaTracks()
  }
}

onBeforeUnmount(() => {
  if (mediaRecorder?.state === 'recording') {
    mediaRecorder.stop()
  }
  stopMediaTracks()
})
</script>

<template>
  <footer class="chat-composer">
    <form
      data-testid="chat-composer-form"
      :class="{ 'chat-composer__form--voice': voiceEnabled }"
      @submit.prevent="submit"
    >
      <textarea
        v-model="message"
        name="portalMessage"
        rows="2"
        maxlength="20000"
        :placeholder="placeholder || '输入消息'"
        aria-label="输入消息"
        :disabled="disabled"
        @keydown.enter.exact.prevent="submit"
      />
      <template v-if="voiceEnabled && !running">
        <input
          ref="fileInput"
          class="chat-composer__file-input"
          data-testid="chat-voice-file-input"
          type="file"
          accept="audio/webm,audio/wav,audio/mpeg,audio/mp4,audio/ogg"
          @change="selectVoiceFile"
        />
        <button
          class="chat-composer__voice"
          type="button"
          title="上传语音"
          aria-label="上传语音"
          :disabled="disabled || voiceBusy || isRecording"
          @click="openVoiceFile"
        >
          <Upload :size="17" />
        </button>
        <button
          class="chat-composer__voice"
          :class="{ 'chat-composer__voice--recording': isRecording }"
          type="button"
          data-testid="chat-voice-record-button"
          :title="isRecording ? '停止录音' : '开始录音'"
          :aria-label="isRecording ? '停止录音' : '开始录音'"
          :disabled="disabled || voiceBusy"
          @click="toggleRecording"
        >
          <MicOff v-if="isRecording" :size="17" />
          <Mic v-else :size="17" />
        </button>
      </template>
      <button
        v-if="running"
        class="chat-composer__stop"
        type="button"
        title="停止生成"
        aria-label="停止生成"
        @click="emit('stop')"
      >
        <CircleStop :size="18" />
      </button>
      <button
        v-else
        class="chat-composer__send"
        type="submit"
        title="发送消息"
        aria-label="发送消息"
        :disabled="!canSend"
      >
        <Send :size="18" />
      </button>
    </form>
    <span v-if="voiceError" class="chat-composer__error" role="alert">
      {{ voiceError }}
    </span>
    <span>回答由 AI 生成，请核对重要信息</span>
  </footer>
</template>

<style scoped>
.chat-composer {
  padding: 11px max(20px, calc((100% - 760px) / 2)) 15px;
  background: #f7f9fc;
  border-top: 1px solid #e9edf3;
}

.chat-composer form {
  min-height: 62px;
  display: grid;
  grid-template-columns: minmax(0, 1fr) 40px;
  align-items: end;
  gap: 8px;
  padding: 9px;
  background: #ffffff;
  border: 1px solid #d4dce8;
  border-radius: 7px;
  box-shadow: 0 6px 18px rgba(31, 48, 75, 0.07);
}

.chat-composer__form--voice {
  grid-template-columns: minmax(0, 1fr) 36px 36px 40px;
}

.chat-composer textarea {
  min-width: 0;
  max-height: 150px;
  padding: 4px 3px;
  resize: none;
  color: #273142;
  background: transparent;
  border: 0;
  font-size: 13px;
  line-height: 1.5;
}

.chat-composer button {
  width: 40px;
  height: 40px;
  display: grid;
  place-items: center;
  color: #ffffff;
  border-radius: 6px;
}

.chat-composer__file-input {
  display: none;
}

.chat-composer .chat-composer__voice {
  width: 36px;
  height: 36px;
  color: #526176;
  background: #ffffff;
  border: 1px solid #d4dce8;
}

.chat-composer .chat-composer__voice--recording {
  color: #ffffff;
  background: #b53d35;
  border-color: #b53d35;
}

.chat-composer__send {
  background: var(--color-accent-strong);
  border: 1px solid var(--color-accent-strong);
}

.chat-composer__stop {
  background: #ffffff;
  border: 1px solid #d8a39e;
  color: var(--color-danger) !important;
}

.chat-composer button:disabled {
  color: #8c96a6;
  background: #e9edf3;
  border-color: #dde3ec;
}

.chat-composer > span {
  display: block;
  margin-top: 7px;
  color: #8a94a3;
  font-size: 9px;
  text-align: center;
}

.chat-composer > .chat-composer__error {
  color: #9a352e;
}

@media (max-width: 720px) {
  .chat-composer {
    padding: 9px 12px 11px;
  }
}
</style>
