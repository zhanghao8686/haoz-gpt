<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { Bot, Check, CircleStop, Copy, LoaderCircle, RefreshCw } from '@lucide/vue'
import {
  renderSafeMarkdown,
  type ChatCitation,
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
  selectCitation: [citation: ChatCitation, messageId: string]
}>()

const messageList = ref<HTMLElement>()
const copiedMessageId = ref<string>()
const messageFingerprint = computed(() => props.messages
  .map(message => `${message.id}:${message.content.length}:${message.status}`)
  .join('|'))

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
          v-if="message.role === 'assistant' && message.content"
          class="chat-markdown"
          v-html="messageHtml(message)"
        />
        <p v-else-if="message.content" class="chat-plain-text">{{ message.content }}</p>
        <div
          v-if="message.role === 'assistant' && message.content && message.status !== 'failed'"
          class="chat-message__actions"
        >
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
        </div>
        <span v-else-if="message.status === 'running'" class="chat-running">
          <LoaderCircle class="spin" :size="14" />
          正在生成回答
        </span>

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

        <CitationList
          v-if="message.citations.length"
          :citations="message.citations"
          :id-prefix="`message-${message.id}`"
          @select="emit('selectCitation', $event, message.id)"
        />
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

.chat-running,
.chat-message__status {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  color: #748092;
  font-size: 11px;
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
