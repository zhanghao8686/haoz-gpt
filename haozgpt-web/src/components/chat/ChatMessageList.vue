<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import {
  Bot,
  Check,
  CircleStop,
  Copy,
  LoaderCircle,
  Link2,
  PanelRightOpen,
  RefreshCw,
} from '@lucide/vue'
import {
  groupCitationsByDocument,
  renderSafeMarkdown,
  type ChatCitation,
  type ChatAudioAttachment,
  type ChatMessage,
} from '../../composables/useAgentRun'
import CitationList from './CitationList.vue'

const props = defineProps<{
  messages: ChatMessage[]
  emptyTitle?: string
  emptyDescription?: string
}>()

const emit = defineEmits<{
  retry: [messageId: string]
  openRunDetail: [messageId: string, runId?: number]
  selectCitation: [citation: ChatCitation, messageId: string, citations: ChatCitation[]]
}>()

const messageList = ref<HTMLElement>()
const copiedMessageId = ref<string>()
const clock = ref(Date.now())
let elapsedTimer: ReturnType<typeof setInterval> | undefined
const messageFingerprint = computed(() => props.messages
  .map(message => `${message.id}:${message.content.length}:${message.status}`)
  .join('|'))
const hasRunningMessage = computed(() => props.messages.some(message =>
  message.role === 'assistant' && message.status === 'running'))

/**
 * 将完成或失败消息渲染为安全 Markdown。
 *
 * @param message 消息
 * @return 安全 HTML
 */
function messageHtml(message: ChatMessage): string {
  return renderSafeMarkdown(message.content)
}

/**
 * 获取消息对应的文件引用分组。
 *
 * @param citations 消息分片引用
 * @return 文件维度引用分组
 */
function citationGroups(citations: ChatCitation[]) {
  return groupCitationsByDocument(citations)
}

/**
 * 格式化消息运行耗时。
 *
 * @param message 助手消息
 * @return 秒级耗时
 */
function messageDuration(message: ChatMessage): string {
  const durationMs = message.durationMs
    ?? (message.status === 'running' && message.startedAt
      ? Math.max(0, clock.value - message.startedAt)
      : undefined)
  return durationMs === undefined ? '' : `${(durationMs / 1000).toFixed(1)} s`
}

/**
 * 返回语音附件的类型和时长摘要。
 *
 * @param attachment 语音附件
 * @return 展示摘要
 */
function audioLabel(attachment: ChatAudioAttachment): string {
  const label = attachment.attachmentType === 'AUDIO_INPUT'
    ? '语音输入'
    : '语音回答'
  return attachment.durationMs
    ? `${label} · ${(attachment.durationMs / 1000).toFixed(1)} s`
    : label
}

/**
 * 复制回答的原始文本，避免复制渲染后的 HTML。
 *
 * @param message 待读取的回答消息
 */
async function copyMessage(message: ChatMessage): Promise<void> {
  if (!message.content || !navigator.clipboard?.writeText) {
    return
  }
  try {
    await navigator.clipboard.writeText(message.content)
    copiedMessageId.value = message.id
  } catch {
    copiedMessageId.value = undefined
  }
}

/**
 * 将消息列表滚动到最新内容。
 */
async function scrollToLatest(): Promise<void> {
  await nextTick()
  if (messageList.value) {
    messageList.value.scrollTop = messageList.value.scrollHeight
  }
}

watch(messageFingerprint, scrollToLatest)
watch(hasRunningMessage, (running) => {
  if (running && !elapsedTimer) {
    clock.value = Date.now()
    elapsedTimer = setInterval(() => {
      clock.value = Date.now()
    }, 200)
  }
  if (!running && elapsedTimer) {
    clearInterval(elapsedTimer)
    elapsedTimer = undefined
  }
}, { immediate: true })
onBeforeUnmount(() => {
  if (elapsedTimer) {
    clearInterval(elapsedTimer)
  }
})
</script>

<template>
  <section ref="messageList" class="chat-message-list" aria-live="polite">
    <div v-if="!messages.length" class="chat-empty">
      <span><Bot :size="25" /></span>
      <h2>{{ emptyTitle || '开始对话' }}</h2>
      <p>{{ emptyDescription || '输入问题，Agent 会按已发布工作流回答。' }}</p>
    </div>

    <article
      v-for="message in messages"
      :key="message.id"
      class="chat-message"
      :class="`chat-message--${message.role}`"
    >
      <div class="chat-message__avatar" aria-hidden="true">
        <Bot v-if="message.role === 'assistant'" :size="16" />
        <span v-else>你</span>
      </div>
      <div class="chat-message__body">
        <div
          v-if="message.role === 'assistant' && message.status === 'running'"
          class="chat-message__progress"
          aria-live="polite"
        >
          <LoaderCircle class="spin" :size="15" />
          <span>{{ message.loadingStage || '正在生成回答' }}</span>
          <small>{{ messageDuration(message) }}</small>
        </div>
        <div
          v-else-if="message.role === 'assistant' && message.status === 'completed'"
          class="chat-message__processed"
        >
          <Check :size="14" />
          已处理
        </div>
        <div
          v-if="message.role === 'assistant'
            && message.status === 'running'
            && !message.content"
          class="chat-message__skeleton"
          aria-label="回答加载中"
        >
          <span class="chat-message__skeleton-line chat-message__skeleton-line--long" />
          <span class="chat-message__skeleton-line chat-message__skeleton-line--medium" />
          <span class="chat-message__skeleton-line chat-message__skeleton-line--short" />
        </div>
        <div
          v-if="message.role === 'assistant' && message.content"
          class="chat-markdown"
          v-html="messageHtml(message)"
        />
        <p v-else-if="message.content" class="chat-plain-text">{{ message.content }}</p>

        <div
          v-if="message.audioAttachments?.length"
          class="chat-message__audio-list"
        >
          <div
            v-for="attachment in message.audioAttachments"
            :key="attachment.id"
            class="chat-message__audio"
          >
            <small>{{ audioLabel(attachment) }}</small>
            <audio
              controls
              preload="none"
              :src="attachment.downloadUrl"
            />
          </div>
        </div>

        <div v-if="message.status === 'stopped'" class="chat-message__status">
          <CircleStop :size="13" />
          已停止生成
        </div>
        <div v-if="message.status === 'failed'" class="chat-message__failure" role="alert">
          <span>
            {{ message.error || '本次回答失败，请重试' }}
            <small v-if="message.requestId">请求标识：{{ message.requestId }}</small>
          </span>
          <button
            type="button"
            :data-testid="`retry-message-${message.id}`"
            @click="emit('retry', message.id)"
          >
            <RefreshCw :size="13" />
            重试
          </button>
        </div>

        <div
          v-if="message.role === 'assistant' && message.content && message.citations.length"
          class="chat-message__citation-links"
          aria-label="回答引用链接"
        >
          <button
            v-for="(group, index) in citationGroups(message.citations)"
            :key="group.key"
            type="button"
            :title="`查看引用文件：${group.documentName}`"
            :aria-label="`查看引用文件：${group.documentName}`"
            @click="emit(
              'selectCitation',
              group.citations[0],
              message.id,
              group.citations,
            )"
          >
            <Link2 :size="12" />
            <span>{{ index + 1 }}</span>
          </button>
        </div>

        <div v-if="message.citations.length" class="chat-message__sources">
          <div class="chat-message__sources-header">
            <span>共 {{ citationGroups(message.citations).length }} 个引用文件</span>
            <Link2 :size="12" />
          </div>
          <CitationList
            :citations="message.citations"
            group-by-document
            :id-prefix="`message-${message.id}`"
            @select="(citation, citations) => emit(
              'selectCitation',
              citation,
              message.id,
              citations,
            )"
          />
        </div>

        <div
          v-if="message.role === 'assistant'
            && (message.status === 'running' || message.content)"
          class="chat-message__actions"
        >
          <span v-if="message.status === 'running'" class="chat-message__running-time">
            <LoaderCircle class="spin" :size="13" />
            运行中 {{ messageDuration(message) }}
          </span>
          <template v-else-if="message.status !== 'failed'">
            <button
              type="button"
              :data-testid="`copy-message-${message.id}`"
              :title="copiedMessageId === message.id ? '已复制' : '复制回答'"
              :aria-label="copiedMessageId === message.id ? '已复制' : '复制回答'"
              @click="copyMessage(message)"
            >
              <Check v-if="copiedMessageId === message.id" :size="13" />
              <Copy v-else :size="13" />
            </button>
            <button
              type="button"
              :data-testid="`retry-message-${message.id}`"
              title="重新生成"
              aria-label="重新生成"
              @click="emit('retry', message.id)"
            >
              <RefreshCw :size="13" />
            </button>
            <button
              v-if="message.runId"
              type="button"
              :data-testid="`run-detail-message-${message.id}`"
              title="运行详情"
              @click="emit('openRunDetail', message.id, message.runId)"
            >
              <PanelRightOpen :size="13" />
              <span>运行详情</span>
            </button>
            <slot name="assistant-actions" :message="message" />
            <span v-if="messageDuration(message)" class="chat-message__duration">
              {{ messageDuration(message) }}
            </span>
          </template>
        </div>
      </div>
    </article>
  </section>
</template>

<style scoped>
.chat-message-list {
  min-height: 0;
  overflow: auto;
  padding: 28px max(24px, calc((100% - 760px) / 2)) 34px;
  scrollbar-width: thin;
}

.chat-empty {
  min-height: 100%;
  display: grid;
  place-content: center;
  justify-items: center;
  padding: 32px;
  text-align: center;
}

.chat-empty > span {
  width: 48px;
  height: 48px;
  display: grid;
  place-items: center;
  color: #17685f;
  background: #e3f4f0;
  border: 1px solid #c9e8e1;
  border-radius: 8px;
}

.chat-empty h2 {
  margin: 14px 0 0;
  color: var(--color-ink);
  font-size: 20px;
}

.chat-empty p {
  max-width: 430px;
  margin: 7px 0 0;
  color: var(--color-muted);
  font-size: 11px;
  line-height: 1.7;
}

.chat-message {
  display: grid;
  grid-template-columns: 30px minmax(0, 1fr);
  gap: 10px;
  margin-bottom: 22px;
}

.chat-message--user {
  grid-template-columns: minmax(0, 1fr) 30px;
}

.chat-message--user .chat-message__avatar {
  grid-column: 2;
}

.chat-message__avatar {
  width: 30px;
  height: 30px;
  display: grid;
  place-items: center;
  color: #17685f;
  background: #e3f4f0;
  border: 1px solid #c9e8e1;
  border-radius: 6px;
  font-size: 9px;
  font-weight: 800;
}

.chat-message--user .chat-message__avatar {
  color: #53606f;
  background: #ffffff;
  border-color: var(--color-line);
}

.chat-message__body {
  width: fit-content;
  max-width: min(680px, 100%);
  padding: 12px 14px;
  color: #28333f;
  background: #ffffff;
  border: 1px solid #dfe5ed;
  border-radius: 7px;
  overflow-wrap: anywhere;
}

.chat-message--user .chat-message__body {
  grid-column: 1;
  grid-row: 1;
  justify-self: end;
  max-width: min(620px, 88%);
  color: #ffffff;
  background: #255fd6;
  border-color: #255fd6;
}

.chat-plain-text {
  margin: 0;
  white-space: pre-wrap;
  font-size: 13px;
  line-height: 1.7;
}

.chat-message__audio-list {
  display: grid;
  gap: 8px;
  margin-top: 9px;
}

.chat-message__audio {
  min-width: 220px;
  display: grid;
  gap: 5px;
}

.chat-message__audio small {
  color: inherit;
  opacity: 0.72;
  font-size: 9px;
}

.chat-message__audio audio {
  width: min(320px, 100%);
  height: 32px;
}

.chat-message__status {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  color: #748092;
  font-size: 11px;
}

.chat-message__progress,
.chat-message__processed {
  display: flex;
  align-items: center;
  gap: 7px;
  color: #718096;
  font-size: 11px;
}

.chat-message__progress small {
  margin-left: auto;
  color: #9aa5b4;
  font-size: 10px;
}

.chat-message__processed {
  color: #5d6b7e;
}

.chat-message__processed svg {
  color: #277b6e;
}

.chat-message__skeleton {
  display: grid;
  gap: 8px;
  width: min(470px, 100%);
  margin-top: 13px;
}

.chat-message__skeleton-line {
  display: block;
  height: 9px;
  border-radius: 999px;
  background: #e8edf3;
  animation: chat-skeleton-pulse 1.25s ease-in-out infinite;
}

.chat-message__skeleton-line--long {
  width: 92%;
}

.chat-message__skeleton-line--medium {
  width: 72%;
  animation-delay: 90ms;
}

.chat-message__skeleton-line--short {
  width: 48%;
  animation-delay: 180ms;
}

@keyframes chat-skeleton-pulse {
  0%,
  100% {
    opacity: 0.52;
  }

  50% {
    opacity: 1;
  }
}

.chat-message__actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
  min-height: 26px;
  margin-top: 13px;
  padding-top: 9px;
  color: #7c899a;
  border-top: 1px solid #edf0f4;
}

.chat-message__actions button {
  min-height: 25px;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 0 6px;
  color: #7a8797;
  background: transparent;
  border: 0;
  border-radius: 4px;
  font-size: 10px;
}

.chat-message__actions button:hover {
  color: #2d62b8;
  background: #f2f6fc;
}

.chat-message__running-time {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: #6f7e90;
  font-size: 10px;
}

.chat-message__duration {
  margin-left: 5px;
  padding-left: 9px;
  color: #8793a2;
  border-left: 1px solid #e1e6ec;
  font-size: 10px;
}

.chat-message__status {
  margin-top: 9px;
}

.chat-message__failure {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-top: 10px;
  padding-top: 10px;
  color: #a13f38;
  border-top: 1px solid #f0d5d1;
  font-size: 10px;
  line-height: 1.5;
}

.chat-message__failure span,
.chat-message__failure small {
  display: block;
}

.chat-message__failure small {
  margin-top: 3px;
  color: #9b6965;
}

.chat-message__failure button {
  flex: 0 0 auto;
  min-height: 28px;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 0 9px;
  color: #8f352f;
  background: #fff7f6;
  border: 1px solid #e9c5c1;
  border-radius: 5px;
  font-size: 10px;
}

.chat-markdown {
  font-size: 13px;
  line-height: 1.72;
}

.chat-markdown :deep(:first-child) {
  margin-top: 0;
}

.chat-markdown :deep(:last-child) {
  margin-bottom: 0;
}

.chat-markdown :deep(h1),
.chat-markdown :deep(h2),
.chat-markdown :deep(h3) {
  margin: 1.2em 0 0.45em;
  color: #1e2937;
  letter-spacing: 0;
  line-height: 1.35;
}

.chat-markdown :deep(h1) {
  font-size: 19px;
}

.chat-markdown :deep(h2) {
  font-size: 16px;
}

.chat-markdown :deep(h3) {
  font-size: 14px;
}

.chat-markdown :deep(p),
.chat-markdown :deep(ul),
.chat-markdown :deep(ol),
.chat-markdown :deep(blockquote),
.chat-markdown :deep(pre),
.chat-markdown :deep(table) {
  margin: 0.7em 0;
}

.chat-markdown :deep(code) {
  padding: 2px 4px;
  color: #ad3b60;
  background: #f3f5f8;
  border-radius: 3px;
  font-family: "SFMono-Regular", Consolas, monospace;
  font-size: 0.9em;
}

.chat-markdown :deep(pre) {
  overflow: auto;
  padding: 12px;
  color: #dbe5f5;
  background: #202b3c;
  border-radius: 6px;
}

.chat-markdown :deep(pre code) {
  padding: 0;
  color: inherit;
  background: transparent;
}

.chat-markdown :deep(blockquote) {
  padding-left: 12px;
  color: #667085;
  border-left: 3px solid #b9c5d6;
}

.chat-markdown :deep(table) {
  width: 100%;
  border-collapse: collapse;
  font-size: 11px;
}

.chat-markdown :deep(th),
.chat-markdown :deep(td) {
  padding: 7px 8px;
  border: 1px solid #dfe5ed;
  text-align: left;
}

.chat-markdown :deep(a) {
  color: var(--color-accent-strong);
}

.chat-message__citation-links {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  margin-top: 10px;
}

.chat-message__citation-links button {
  width: 22px;
  height: 22px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 2px;
  padding: 0;
  color: #2866c8;
  background: #eef4ff;
  border: 1px solid #d4e2ff;
  border-radius: 50%;
  font-size: 9px;
}

.chat-message__citation-links button:hover {
  color: #174f9f;
  background: #e1ebff;
}

.chat-message__sources {
  margin-top: 12px;
}

.chat-message__sources-header {
  display: flex;
  align-items: center;
  gap: 5px;
  padding: 0 2px;
  color: #738092;
  font-size: 10px;
}

.chat-message__sources-header svg {
  color: #8a99ad;
}

@media (max-width: 720px) {
  .chat-message-list {
    padding: 22px 14px 26px;
  }

  .chat-message__body,
  .chat-message--user .chat-message__body {
    max-width: 92%;
  }
}
</style>
