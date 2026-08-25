<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref, watch } from 'vue'
import {
  Check,
  LoaderCircle,
  PanelRightOpen,
  RefreshCw,
  ShieldAlert,
  X,
} from '@lucide/vue'
import { useRoute, useRouter } from 'vue-router'
import { apiErrorMessage, apiRequest } from '../../../api'
import ChatComposer from '../../../components/chat/ChatComposer.vue'
import ChatMessageList from '../../../components/chat/ChatMessageList.vue'
import CitationSourceDrawer from '../../../components/chat/CitationSourceDrawer.vue'
import RunDetailDrawer from '../../../components/chat/RunDetailDrawer.vue'
import RunTransparencyPanel from '../../../components/chat/RunTransparencyPanel.vue'
import {
  citationElementId,
  citationKey,
  createAssistantMessage,
  useAgentRun,
  type ChatCitation,
  type ChatMessage,
  type ChatMessageStatus,
} from '../../../composables/useAgentRun'

interface DebugMessage {
  id: number
  role: 'USER' | 'ASSISTANT'
  content: string
  createdAt?: string
  runId?: number
  citations?: ChatCitation[]
  status?: string
  durationMs?: number
  requestId?: string
}

interface DebugConversation {
  id: number
  title: string
  agentId: number
  draftVersion: number
  messages?: DebugMessage[]
}

const props = defineProps<{
  agentId: number
  openingMessage?: string
  suggestedQuestions: string[]
  ensureSaved: () => Promise<boolean>
}>()

const route = useRoute()
const router = useRouter()
const conversation = ref<DebugConversation>()
const messages = ref<ChatMessage[]>([])
const draftMessage = ref('')
const isLoading = ref(true)
const isResetting = ref(false)
const confirmationSubmitting = ref(false)
const confirmationError = ref('')
const pageError = ref('')
const runPanelOpen = ref(false)
const runDetailOpen = ref(false)
const selectedRunId = ref<number>()
const sourceCitations = ref<ChatCitation[]>([])
const runner = useAgentRun()
let messageSequence = 0
let loadSequence = 0

/**
 * 读取路由中的调试会话主键。
 *
 * @return 合法会话主键
 */
function routeConversationId(): number | undefined {
  const rawValue = route.query.debugConversationId
  const value = Array.isArray(rawValue) ? rawValue[0] : rawValue
  if (typeof value !== 'string' || !/^[1-9]\d*$/.test(value)) {
    return undefined
  }
  const parsed = Number(value)
  return Number.isSafeInteger(parsed) ? parsed : undefined
}

/**
 * 将服务端消息状态转换为聊天组件状态。
 *
 * @param status 服务端状态
 * @return 聊天消息状态
 */
function messageStatus(status?: string): ChatMessageStatus {
  const normalized = status?.toLowerCase()
  return normalized === 'failed'
    || normalized === 'stopped'
    || normalized === 'running'
    || normalized === 'completed'
    ? normalized
    : 'completed'
}

/**
 * 将调试会话消息转换为聊天组件消息。
 *
 * @param message 服务端消息
 * @return 聊天消息
 */
function toChatMessage(message: DebugMessage): ChatMessage {
  const status = message.role === 'USER' ? 'completed' : messageStatus(message.status)
  const stoppedFallback = status === 'stopped' && message.content === '生成已停止'
  return {
    id: `persisted-${message.id}`,
    role: message.role === 'USER' ? 'user' : 'assistant',
    content: status === 'failed' || stoppedFallback ? '' : message.content,
    status,
    citations: message.citations ?? [],
    durationMs: message.durationMs,
    runId: message.runId,
    requestId: message.requestId,
    error: status === 'failed' ? message.content : undefined,
    createdAt: message.createdAt,
  }
}

/**
 * 恢复一个已有调试会话。
 *
 * @param conversationId 会话主键
 */
async function loadConversation(conversationId: number): Promise<void> {
  const detail = await apiRequest<DebugConversation>(
    `/api/admin/v1/agents/${props.agentId}/debug-conversations/${conversationId}`,
  )
  conversation.value = detail
  const restoredMessages = (detail.messages ?? []).map(toChatMessage)
  messages.value = restoredMessages
  runner.restore([...restoredMessages].reverse().find(message =>
    message.role === 'assistant'
    && (message.runId !== undefined || message.citations.length > 0)))
}

/**
 * 创建新的持久化调试会话并写回路由。
 */
async function createConversation(): Promise<void> {
  const created = await apiRequest<DebugConversation>(
    `/api/admin/v1/agents/${props.agentId}/debug-conversations`,
    { method: 'POST' },
  )
  conversation.value = created
  messages.value = []
  runner.restore()
  await router.replace({
    query: {
      ...route.query,
      debugConversationId: String(created.id),
    },
  })
}

/**
 * 根据当前 Agent 和路由恢复或创建调试会话。
 */
async function initializeConversation(): Promise<void> {
  const requestSequence = ++loadSequence
  runner.restore()
  conversation.value = undefined
  messages.value = []
  sourceCitations.value = []
  runDetailOpen.value = false
  selectedRunId.value = undefined
  isLoading.value = true
  pageError.value = ''
  sourceCitations.value = []
  runDetailOpen.value = false
  try {
    const conversationId = routeConversationId()
    if (conversationId) {
      await loadConversation(conversationId)
    } else {
      await createConversation()
    }
  } catch (error) {
    if (requestSequence === loadSequence) {
      pageError.value = apiErrorMessage(error, '无法准备调试会话')
    }
  } finally {
    if (requestSequence === loadSequence) {
      isLoading.value = false
    }
  }
}

/**
 * 保存最新配置后向当前调试会话发送消息。
 *
 * @param content 用户消息
 */
async function sendMessage(content: string): Promise<void> {
  if (!conversation.value || runner.isRunning.value) {
    return
  }
  pageError.value = ''
  if (!await props.ensureSaved()) {
    return
  }
  messageSequence += 1
  const userMessage: ChatMessage = {
    id: `debug-user-${messageSequence}`,
    role: 'user',
    content,
    status: 'completed',
    citations: [],
  }
  messageSequence += 1
  const assistantMessage = createAssistantMessage(`debug-assistant-${messageSequence}`)
  messages.value.push(userMessage, assistantMessage)
  const reactiveAssistant = messages.value[messages.value.length - 1]
  await runner.start({
    endpoint: `/api/admin/v1/agents/${props.agentId}`
      + `/debug-conversations/${conversation.value.id}/runs`,
    body: { message: content },
    assistantMessage: reactiveAssistant,
  })
}

/**
 * 使用失败回答前的用户问题重新发送。
 *
 * @param messageId 失败消息标识
 */
async function retryMessage(messageId: string): Promise<void> {
  const failedIndex = messages.value.findIndex(message => message.id === messageId)
  const userMessage = failedIndex > 0 ? messages.value[failedIndex - 1] : undefined
  if (userMessage?.role === 'user') {
    await sendMessage(userMessage.content)
  }
}

/**
 * 删除旧调试上下文并创建新会话。
 */
async function resetConversation(): Promise<void> {
  if (!conversation.value || runner.isRunning.value || isResetting.value) {
    return
  }
  isResetting.value = true
  pageError.value = ''
  try {
    await apiRequest<void>(
      `/api/admin/v1/agents/${props.agentId}/debug-conversations/${conversation.value.id}`,
      { method: 'DELETE' },
    )
    await createConversation()
  } catch (error) {
    pageError.value = apiErrorMessage(error, '重置调试会话失败')
  } finally {
    isResetting.value = false
  }
}

/**
 * 使用预设问题开始调试。
 *
 * @param question 预设问题
 */
async function sendSuggestedQuestion(question: string): Promise<void> {
  await sendMessage(question)
}

/**
 * 提交一次性工具确认决定。
 *
 * @param decision 同意或拒绝
 */
async function resolveToolConfirmation(decision: 'APPROVE' | 'REJECT'): Promise<void> {
  const confirmation = runner.run.pendingToolConfirmation
  if (!confirmation || confirmationSubmitting.value) {
    return
  }
  confirmationSubmitting.value = true
  confirmationError.value = ''
  try {
    await apiRequest(
      `/api/public/v1/tool-calls/${confirmation.toolCallId}/confirmation`,
      {
        method: 'POST',
        body: JSON.stringify({
          confirmationToken: confirmation.confirmationToken,
          decision,
        }),
      },
    )
  } catch (error) {
    confirmationError.value = apiErrorMessage(error, '提交工具确认失败')
  } finally {
    confirmationSubmitting.value = false
  }
}

/**
 * 打开回答引用的文件分片弹窗。
 *
 * @param citation 引用
 * @param messageId 消息标识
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
 * 打开指定回答对应的运行详情。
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
 * 从运行面板引用定位回对应回答。
 *
 * @param citation 引用
 * @param citations 同一文件的全部引用分片
 */
async function selectMessageCitation(
  citation: ChatCitation,
  citations: ChatCitation[],
): Promise<void> {
  const key = citationKey(citation)
  const matchingMessages = [...messages.value].reverse().filter(message =>
    message.citations.some(existing => citationKey(existing) === key))
  const message = matchingMessages.find(item => item.runId === runner.run.runId)
    ?? matchingMessages[0]
  if (!message) {
    return
  }
  sourceCitations.value = citations.length ? citations : [citation]
  runPanelOpen.value = false
  await nextTick()
  document.getElementById(citationElementId(`message-${message.id}`, citation))
    ?.scrollIntoView({ block: 'nearest' })
}

watch(() => props.agentId, initializeConversation, { immediate: true })
onBeforeUnmount(() => {
  loadSequence += 1
  runner.stop()
})
</script>

<template>
  <section class="conversation-debug">
    <header>
      <div>
        <strong>调试预览</strong>
        <small v-if="conversation">草稿会话 · {{ conversation.title }}</small>
        <small v-else>使用最新已保存草稿</small>
      </div>
      <button
        type="button"
        data-testid="reset-debug-conversation"
        title="重置调试会话"
        aria-label="重置调试会话"
        :disabled="isLoading || isResetting || runner.isRunning.value"
        @click="resetConversation"
      >
        <LoaderCircle v-if="isResetting" class="spin" :size="16" />
        <RefreshCw v-else :size="16" />
      </button>
      <button
        type="button"
        title="打开运行详情"
        aria-label="打开运行详情"
        @click="runPanelOpen = true"
      >
        <PanelRightOpen :size="17" />
      </button>
    </header>

    <div v-if="isLoading" class="conversation-debug__state" aria-live="polite">
      <LoaderCircle class="spin" :size="20" />
      正在恢复调试会话
    </div>

    <div v-else class="conversation-debug__workspace">
      <div class="conversation-debug__conversation">
        <ChatMessageList
          :messages="messages"
          empty-title="测试当前对话 Agent"
          :empty-description="openingMessage || '发送问题，查看真实回答、运行过程和引用。'"
          @retry="retryMessage"
          @open-run-detail="openMessageRunDetail"
          @select-citation="openCitationSource"
        />
        <section
          v-if="runner.run.pendingToolConfirmation"
          class="tool-confirmation"
          data-testid="tool-confirmation"
          aria-live="assertive"
        >
          <span><ShieldAlert :size="17" /></span>
          <div>
            <strong>{{ runner.run.pendingToolConfirmation.toolName }}</strong>
            <p>{{ runner.run.pendingToolConfirmation.summary }}</p>
            <small>
              风险等级：{{ runner.run.pendingToolConfirmation.riskLevel }}
              <template v-if="runner.run.pendingToolConfirmation.expiresAt">
                · 确认将在 {{ runner.run.pendingToolConfirmation.expiresAt }} 失效
              </template>
            </small>
            <em v-if="confirmationError" role="alert">{{ confirmationError }}</em>
          </div>
          <div class="tool-confirmation__actions">
            <button
              type="button"
              data-testid="reject-tool-call"
              :disabled="confirmationSubmitting"
              @click="resolveToolConfirmation('REJECT')"
            >
              <X :size="14" />
              拒绝
            </button>
            <button
              type="button"
              data-testid="approve-tool-call"
              class="primary"
              :disabled="confirmationSubmitting"
              @click="resolveToolConfirmation('APPROVE')"
            >
              <LoaderCircle v-if="confirmationSubmitting" class="spin" :size="14" />
              <Check v-else :size="14" />
              同意
            </button>
          </div>
        </section>
        <div
          v-if="!messages.length && suggestedQuestions.length"
          class="conversation-debug__suggestions"
        >
          <button
            v-for="question in suggestedQuestions"
            :key="question"
            type="button"
            @click="sendSuggestedQuestion(question)"
          >
            {{ question }}
          </button>
        </div>
        <ChatComposer
          v-model="draftMessage"
          :running="runner.isRunning.value"
          :disabled="!conversation || isLoading"
          placeholder="输入一条消息调试最新草稿"
          @send="sendMessage"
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

    <p v-if="pageError" class="conversation-debug__error" role="alert">{{ pageError }}</p>
  </section>
</template>

<style scoped>
.conversation-debug {
  position: relative;
  width: 100%;
  height: 100%;
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-rows: 54px minmax(0, 1fr);
  overflow: hidden;
  background: #f7f9fc;
}

.conversation-debug > header {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 32px 32px;
  align-items: center;
  gap: 6px;
  padding: 0 12px;
  background: #ffffff;
  border-bottom: 1px solid var(--color-line);
}

.conversation-debug header strong,
.conversation-debug header small {
  display: block;
}

.conversation-debug header strong {
  color: var(--color-ink);
  font-size: 11px;
}

.conversation-debug header small {
  margin-top: 3px;
  color: var(--color-subtle);
  font-size: 8px;
}

.conversation-debug header button {
  width: 32px;
  height: 32px;
  display: grid;
  place-items: center;
  color: #596679;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 5px;
}

.conversation-debug__workspace {
  position: relative;
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-columns: minmax(0, 1fr) 300px;
  overflow: hidden;
}

.conversation-debug__conversation {
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-rows: minmax(0, 1fr) auto auto;
}

.conversation-debug__suggestions {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  padding: 0 16px 9px;
}

.tool-confirmation {
  display: grid;
  grid-template-columns: 30px minmax(0, 1fr) auto;
  align-items: center;
  gap: 10px;
  margin: 0 16px 9px;
  padding: 11px 12px;
  color: #6f3f13;
  background: #fff8eb;
  border: 1px solid #ead6ae;
  border-radius: 6px;
}

.tool-confirmation > span {
  width: 30px;
  height: 30px;
  display: grid;
  place-items: center;
  background: #fff0cf;
  border-radius: 5px;
}

.tool-confirmation strong,
.tool-confirmation p,
.tool-confirmation small,
.tool-confirmation em {
  display: block;
}

.tool-confirmation strong {
  font-size: 10px;
}

.tool-confirmation p {
  margin: 3px 0 0;
  color: #735126;
  font-size: 9px;
}

.tool-confirmation small,
.tool-confirmation em {
  margin-top: 3px;
  font-size: 8px;
  font-style: normal;
}

.tool-confirmation em {
  color: #963b35;
}

.tool-confirmation__actions {
  display: flex;
  gap: 6px;
}

.tool-confirmation__actions button {
  min-height: 30px;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 0 9px;
  color: #6a4b24;
  background: #ffffff;
  border: 1px solid #dfc89e;
  border-radius: 5px;
  font-size: 9px;
  font-weight: 700;
}

.tool-confirmation__actions button.primary {
  color: #ffffff;
  background: #9a641f;
  border-color: #9a641f;
}

.conversation-debug__suggestions button {
  min-height: 30px;
  padding: 0 10px;
  color: #355a92;
  background: #ffffff;
  border: 1px solid #d8e2f1;
  border-radius: 5px;
  font-size: 9px;
}

.conversation-debug__state {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: var(--color-muted);
  font-size: 10px;
}

.conversation-debug__error {
  position: absolute;
  top: 62px;
  left: 50%;
  z-index: 40;
  max-width: calc(100% - 32px);
  margin: 0;
  padding: 8px 10px;
  color: #963b35;
  background: #fff4f2;
  border: 1px solid #efcfcb;
  border-radius: 5px;
  transform: translateX(-50%);
  font-size: 9px;
}

@media (max-width: 1100px) {
  .conversation-debug__workspace {
    display: block;
  }

  .conversation-debug__conversation {
    height: 100%;
  }
}

@media (max-width: 640px) {
  .tool-confirmation {
    grid-template-columns: 30px minmax(0, 1fr);
  }

  .tool-confirmation__actions {
    grid-column: 1 / -1;
    justify-content: flex-end;
  }
}
</style>
