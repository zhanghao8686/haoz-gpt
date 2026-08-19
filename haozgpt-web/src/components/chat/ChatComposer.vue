<script setup lang="ts">
import { computed } from 'vue'
import { CircleStop, Send } from '@lucide/vue'

const props = defineProps<{
  running: boolean
  disabled?: boolean
  placeholder?: string
}>()

const message = defineModel<string>({ default: '' })
const emit = defineEmits<{
  send: [message: string]
  stop: []
}>()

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
</script>

<template>
  <footer class="chat-composer">
    <form data-testid="chat-composer-form" @submit.prevent="submit">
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

@media (max-width: 720px) {
  .chat-composer {
    padding: 9px 12px 11px;
  }
}
</style>
