<script setup lang="ts">
import { inject, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import {
  Bot,
  CircleAlert,
  LoaderCircle,
  PanelRightOpen,
} from '@lucide/vue'
import { useRoute, useRouter } from 'vue-router'
import { apiErrorMessage, apiRequest } from '../../api'
import {
  citationElementId,
  citationKey,
  createAssistantMessage,
  useAgentRun,
  type ChatCitation,
  type ChatAudioAttachment,
  type ChatMessage,
} from '../../composables/useAgentRun'
import ChatComposer from '../../components/chat/ChatComposer.vue'
import ChatMessageList from '../../components/chat/ChatMessageList.vue'
import CitationSourceDrawer from '../../components/chat/CitationSourceDrawer.vue'
import RunDetailDrawer from '../../components/chat/RunDetailDrawer.vue'
import RunTransparencyPanel from '../../components/chat/RunTransparencyPanel.vue'
import { portalContextKey } from './portalContext'

interface PortalMessage {
  id: number
  role: 'USER' | 'ASSISTANT'
  content: string
  createdAt?: string
  runId?: number
  citations?: ChatCitation[]
  status?: ChatMessage['status']
  durationMs?: number
  requestId?: string
  audioAttachments?: ChatAudioAttachment[]
}

interface PortalConversation {
  id: number
  title: string
  agentId: number
  agentName: string
  publicationVersion: number
  openingMessage?: string
  suggestedQuestions: string[]
  messages: PortalMessage[]
}

const route = useRoute()
const router = useRouter()
const portalContext = inject(portalContextKey)
const conversation = ref<PortalConversation>()
const messages = ref<ChatMessage[]>([])
const draftMessage = ref('')
const isLoading = ref(true)
const pageError = ref('')
const runPanelOpen = ref(false)
const runDetailOpen = ref(false)
const selectedRunId = ref<number>()
const sourceCitations = ref<ChatCitation[]>([])
const runner = useAgentRun()
let messageSequence = 0
let loadSequence = 0

/**
 * 读取当前路由会话主键。
 *
 * @return 会话主键
 */
function conversationId(): number {
  return Number(route.params.conversationId)
}

/**
 * 查询并恢复当前门户会话。
 */
async function loadConversation(): Promise<void> {
  const requestedId = conversationId()
  const requestSequence = ++loadSequence
  isLoading.value = true
  pageError.value = ''
  try {
    const detail = await apiRequest<PortalConversation>(
      `/api/admin/v1/portal/conversations/${requestedId}`,
    )
    if (requestSequence !== loadSequence) {
      return
    }
    conversation.value = detail
    const restoredMessages: ChatMessage[] = detail.messages.map(message => {
      const status = message.role === 'USER' ? 'completed' : message.status ?? 'completed'
      const fallbackStopped = status === 'stopped' && message.content === '生成已停止'
      return {
        id: `persisted-${message.id}`,
        role: message.role === 'USER' ? 'user' : 'assistant',
        content: status === 'failed' || fallbackStopped ? '' : message.content,
        status,
        citations: message.citations ?? [],
        durationMs: message.durationMs,
        runId: message.runId,
        requestId: message.requestId,
        error: status === 'failed' ? message.content : undefined,
        createdAt: message.createdAt,
        audioAttachments: message.audioAttachments ?? [],
      }
    })
    messages.value = restoredMessages
    sourceCitations.value = []
    runDetailOpen.value = false
    selectedRunId.value = undefined
    runner.restore([...restoredMessages].reverse().find(message =>
      message.role === 'assistant'
      && (message.runId !== undefined || message.citations.length > 0)))
  } catch (error) {
    if (requestSequence !== loadSequence) {
      return
    }
    pageError.value = apiErrorMessage(error, '无法加载门户会话')
  } finally {
    if (requestSequence === loadSequence) {
      isLoading.value = false
    }
  }
}

/**
 * 切换路由会话前清除上一会话状态，再加载新会话。
 */
async function changeConversation(): Promise<void> {
  conversation.value = undefined
  messages.value = []
  runPanelOpen.value = false
  runDetailOpen.value = false
  selectedRunId.value = undefined
  sourceCitations.value = []
  runner.restore()
  await loadConversation()
}

/**
 * 向固定发布版本会话发送一条消息。
 *
 * @param content 用户消息
 */
async function sendMessage(content: string): Promise<void> {
  if (!conversation.value || runner.isRunning.value) {
    return
  }
  messageSequence += 1
  const userMessage: ChatMessage = {
    id: `user-${messageSequence}`,
    role: 'user',
    content,
    status: 'completed',
    citations: [],
  }
  messageSequence += 1
  const assistantMessage = createAssistantMessage(`assistant-${messageSequence}`)
  messages.value.push(userMessage, assistantMessage)
  const reactiveAssistantMessage = messages.value[messages.value.length - 1]
  pageError.value = ''
  sourceCitations.value = []
  runDetailOpen.value = false
  selectedRunId.value = undefined

  await runner.start({
    endpoint: `/api/admin/v1/portal/conversations/${conversation.value.id}/runs`,
    body: { message: content },
    assistantMessage: reactiveAssistantMessage,
  })

  if (
    reactiveAssistantMessage.status === 'completed'
    || reactiveAssistantMessage.status === 'stopped'
  ) {
    await loadConversation()
  }
  await portalContext?.refreshConversations()
}

/**
 * 上传或录制语音，并在 ASR 成功后使用转写文本运行会话。
 *
 * @param file 音频文件
 */
async function sendVoice(file: File): Promise<void> {
  if (!conversation.value || runner.isRunning.value) {
    return
  }
  messageSequence += 1
  const assistantMessage = createAssistantMessage(`assistant-${messageSequence}`)
  messages.value.push(assistantMessage)
  const reactiveAssistantMessage = messages.value[messages.value.length - 1]
  const body = new FormData()
  body.append('audio', file)
  pageError.value = ''
  sourceCitations.value = []
  runDetailOpen.value = false
  selectedRunId.value = undefined

  await runner.start({
    endpoint: `/api/admin/v1/portal/conversations/${conversation.value.id}/voice-runs`,
    body,
    assistantMessage: reactiveAssistantMessage,
  })

  if (
    reactiveAssistantMessage.status === 'completed'
    || reactiveAssistantMessage.status === 'stopped'
  ) {
    await loadConversation()
  } else if (reactiveAssistantMessage.status === 'failed') {
    messages.value = messages.value.filter(message => message !== reactiveAssistantMessage)
    pageError.value = reactiveAssistantMessage.error || '语音识别失败，请稍后重试'
  }
  await portalContext?.refreshConversations()
}

/**
 * 使用失败回答前的原问题重试。
 *
 * @param messageId 失败助手消息标识
 */
async function retryMessage(messageId: string): Promise<void> {
  const failedIndex = messages.value.findIndex(message => message.id === messageId)
  const userMessage = failedIndex > 0 ? messages.value[failedIndex - 1] : undefined
  if (userMessage?.role === 'user') {
    await sendMessage(userMessage.content)
  }
}

/**
 * 使用门户预设问题开始对话。
 *
 * @param question 预设问题
 */
async function sendSuggestedQuestion(question: string): Promise<void> {
  await sendMessage(question)
}

/**
 * 打开回答引用的文件分片弹窗。
 *
 * @param citation 引用
 * @param messageId 引用所属消息标识
 * @param citations 同一文件的全部引用分片
 */
function openCitationSource(
  citation: ChatCitation,
  _messageId: string,
  citations: ChatCitation[],
): void {
  sourceCitations.value = citations.length ? citations : [citation]
  runPanelOpen.value = false
}

/**
 * 打开指定回答对应的完整运行详情。
 *
 * @param _messageId 消息标识
 * @param runId 运行主键
 */
function openMessageRunDetail(_messageId: string, runId?: number): void {
  selectedRunId.value = runId
  runDetailOpen.value = true
}

/**
 * 关闭运行详情并清理当前选中的运行。
 */
function closeRunDetail(): void {
  runDetailOpen.value = false
  selectedRunId.value = undefined
}

/**
 * 从运行详情引用返回最近一条包含该来源的回答。
 *
 * @param citation 引用
 * @param citations 同一文件的全部引用分片
 */
async function selectMessageCitation(
  citation: ChatCitation,
  citations: ChatCitation[],
): Promise<void> {
  const key = citationKey(citation)
  const matchingMessages = [...messages.value].reverse().filter(item =>
    item.citations.some(existing => citationKey(existing) === key))
  const message = matchingMessages.find(item => item.runId === runner.run.runId)
    ?? matchingMessages[0]
  if (!message) {
    return
  }
  sourceCitations.value = citations.length ? citations : [citation]
  runPanelOpen.value = false
  await nextTick()
  const target = document.getElementById(
    citationElementId(`message-${message.id}`, citation),
  )
  target?.scrollIntoView({ block: 'nearest' })
}

watch(
  () => route.params.conversationId,
  changeConversation,
  { immediate: true },
)

onBeforeUnmount(() => {
  loadSequence += 1
  runner.stop()
})
</script>

<template>
  <section class="portal-chat">
    <div v-if="isLoading" class="portal-chat__state" aria-live="polite">
      <LoaderCircle class="spin" :size="20" />
      正在恢复会话
    </div>

    <div v-else-if="pageError && !conversation" class="portal-chat__state" role="alert">
      <CircleAlert :size="23" />
      <strong>会话不可用</strong>
      <span>{{ pageError }}</span>
      <button type="button" @click="router.push('/portal')">返回门户</button>
    </div>

    <template v-else-if="conversation">
      <header class="portal-chat__header">
        <span class="portal-chat__agent-icon"><Bot :size="17" /></span>
        <div>
          <strong>{{ conversation.agentName }}</strong>
          <small>{{ conversation.title }} · 发布版本 v{{ conversation.publicationVersion }}</small>
        </div>
        <button
          type="button"
          data-testid="open-run-panel"
          title="打开运行详情"
          aria-label="打开运行详情"
          @click="runPanelOpen = true"
        >
          <PanelRightOpen :size="18" />
        </button>
      </header>

      <div class="portal-chat__workspace">
        <div class="portal-chat__conversation">
          <ChatMessageList
            :messages="messages"
            :empty-title="conversation.agentName"
            :empty-description="conversation.openingMessage
              || '发送问题，查看回答、运行节点和知识库引用。'"
            @retry="retryMessage"
            @open-run-detail="openMessageRunDetail"
            @select-citation="openCitationSource"
          />
          <div
            v-if="!messages.length && conversation.suggestedQuestions.length"
            class="portal-chat__suggestions"
          >
            <button
              v-for="(question, index) in conversation.suggestedQuestions"
              :key="question"
              type="button"
              :data-testid="`suggested-question-${index}`"
              @click="sendSuggestedQuestion(question)"
            >
              {{ question }}
            </button>
          </div>
          <ChatComposer
            v-model="draftMessage"
            :running="runner.isRunning.value"
            :disabled="isLoading"
            voice-enabled
            :voice-busy="runner.isRunning.value"
            @send="sendMessage"
            @voice="sendVoice"
            @stop="runner.stop"
          />
        </div>
        <RunTransparencyPanel
          :run="runner.run"
          :open="runPanelOpen"
          @close="runPanelOpen = false"
          @open-detail="runDetailOpen = true"
          @select-citation="selectMessageCitation"
        />
        <CitationSourceDrawer
          :citations="sourceCitations"
          :open="sourceCitations.length > 0"
          @close="sourceCitations = []"
        />
        <RunDetailDrawer
          :run="runner.run"
          :run-id="selectedRunId ?? runner.run.runId"
          :endpoint="(selectedRunId ?? runner.run.runId)
            ? `/api/admin/v1/agent-runs/${selectedRunId ?? runner.run.runId}`
            : undefined"
          :open="runDetailOpen"
          @close="closeRunDetail"
        />
      </div>

      <p v-if="pageError" class="portal-chat__error" role="alert">{{ pageError }}</p>
    </template>
  </section>
</template>

<style scoped>
.portal-chat {
  position: relative;
  width: 100%;
  height: 100%;
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-rows: 62px minmax(0, 1fr);
  background: #f7f9fc;
}

.portal-chat__header {
  min-width: 0;
  display: grid;
  grid-template-columns: 34px minmax(0, 1fr) 34px;
  align-items: center;
  gap: 10px;
  padding: 0 15px;
  background: #ffffff;
  border-bottom: 1px solid var(--color-line);
}

.portal-chat__agent-icon {
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  color: #17685f;
  background: #e3f4f0;
  border: 1px solid #c9e8e1;
  border-radius: 7px;
}

.portal-chat__header strong,
.portal-chat__header small {
  min-width: 0;
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.portal-chat__header strong {
  color: var(--color-ink);
  font-size: 12px;
}

.portal-chat__header small {
  margin-top: 3px;
  color: var(--color-subtle);
  font-size: 9px;
}

.portal-chat__header > button {
  width: 34px;
  height: 34px;
  display: none;
  place-items: center;
  color: #596679;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}

.portal-chat__workspace {
  position: relative;
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-columns: minmax(0, 1fr) 300px;
  overflow: hidden;
}

.portal-chat__conversation {
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-rows: minmax(0, 1fr) auto;
}

.portal-chat__state {
  grid-row: 1 / -1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 9px;
  padding: 24px;
  color: var(--color-muted);
  text-align: center;
  font-size: 11px;
}

.portal-chat__state strong {
  color: var(--color-ink);
  font-size: 15px;
}

.portal-chat__state button {
  min-height: 34px;
  padding: 0 13px;
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 0;
  border-radius: 6px;
  font-size: 10px;
}

.portal-chat__error {
  position: absolute;
  top: 72px;
  left: 50%;
  z-index: 20;
  max-width: min(500px, calc(100% - 32px));
  margin: 0;
  padding: 9px 12px;
  color: #963b35;
  background: #fff4f2;
  border: 1px solid #efcfcb;
  border-radius: 6px;
  transform: translateX(-50%);
  font-size: 10px;
}

@media (max-width: 1100px) {
  .portal-chat__workspace {
    display: block;
  }

  .portal-chat__conversation {
    height: 100%;
  }

  .portal-chat__header > button {
    display: grid;
  }
}

@media (max-width: 760px) {
  .portal-chat__header {
    padding-left: 54px;
  }
}
</style>
