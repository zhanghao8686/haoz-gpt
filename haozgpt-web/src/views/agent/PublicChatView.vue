<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import {
  CircleAlert,
  LoaderCircle,
  PanelRightOpen,
  Sparkles,
} from '@lucide/vue'
import { apiErrorMessage, apiRequest } from '../../api'
import ChatComposer from '../../components/chat/ChatComposer.vue'
import ChatMessageList from '../../components/chat/ChatMessageList.vue'
import CitationSourceDrawer from '../../components/chat/CitationSourceDrawer.vue'
import RunDetailDrawer from '../../components/chat/RunDetailDrawer.vue'
import RunTransparencyPanel from '../../components/chat/RunTransparencyPanel.vue'
import {
  citationElementId,
  citationKey,
  createAssistantMessage,
  useAgentRun,
  type ChatCitation,
  type ChatMessage,
} from '../../composables/useAgentRun'

interface PublicAgent {
  agentId: number
  name: string
  description?: string
  versionNo: number
  openingMessage?: string
  suggestedQuestions: string[]
}

interface PublicAgentResponse extends Omit<PublicAgent, 'suggestedQuestions'> {
  suggestedQuestions?: unknown
}

const props = defineProps<{
  agentId: number
}>()

const publicAgent = ref<PublicAgent>()
const messages = ref<ChatMessage[]>([])
const draftMessage = ref('')
const pageError = ref('')
const isLoading = ref(true)
const runPanelOpen = ref(false)
const runDetailOpen = ref(false)
const sourceCitations = ref<ChatCitation[]>([])
const runner = useAgentRun()
const sessionId = createPublicSessionId()
let messageSequence = 0

/**
 * 创建当前浏览器公开聊天使用的匿名会话标识。
 *
 * @return 匿名会话标识
 */
function createPublicSessionId(): string {
  return typeof crypto.randomUUID === 'function'
    ? crypto.randomUUID()
    : `public-${Date.now()}-${Math.random().toString(16).slice(2)}`
}

/**
 * 兼容旧发布快照中缺少预设问题的情况。
 *
 * @param response 公开 Agent 原始响应
 * @return 可直接供页面使用的公开 Agent
 */
function normalizePublicAgent(response: PublicAgentResponse): PublicAgent {
  const suggestedQuestions = Array.isArray(response.suggestedQuestions)
    ? response.suggestedQuestions.filter(
      (question): question is string => typeof question === 'string',
    ).map(question => question.trim()).filter(Boolean)
    : []
  return {
    ...response,
    suggestedQuestions,
  }
}

/**
 * 查询公开 Agent 的名称和发布版本。
 */
async function loadPublicAgent(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  try {
    const response = await apiRequest<PublicAgentResponse>(
      `/api/public/v1/chat/${props.agentId}`,
    )
    publicAgent.value = normalizePublicAgent(response)
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法连接公开聊天服务')
  } finally {
    isLoading.value = false
  }
}

/**
 * 向公开 Agent 发送消息并消费真实 SSE 运行事件。
 *
 * @param content 用户消息
 */
async function sendMessage(content: string): Promise<void> {
  if (!publicAgent.value || runner.isRunning.value) {
    return
  }
  messageSequence += 1
  const userMessage: ChatMessage = {
    id: `public-user-${messageSequence}`,
    role: 'user',
    content,
    status: 'completed',
    citations: [],
  }
  messageSequence += 1
  const assistantMessage = createAssistantMessage(`public-assistant-${messageSequence}`)
  messages.value.push(userMessage, assistantMessage)
  const reactiveAssistantMessage = messages.value[messages.value.length - 1]
  sourceCitations.value = []
  runDetailOpen.value = false

  await runner.start({
    endpoint: `/api/public/v1/chat/${props.agentId}/runs`,
    body: {
      message: content,
      sessionId,
    },
    assistantMessage: reactiveAssistantMessage,
    credentials: 'omit',
  })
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
 * 使用公开 Agent 预设问题开始对话。
 *
 * @param question 预设问题
 */
async function sendSuggestedQuestion(question: string): Promise<void> {
  await sendMessage(question)
}

/**
 * 打开回答引用的文件分片弹窗。
 *
 * @param citation 回答引用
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
 * 打开回答对应的运行摘要。
 *
 * @param messageId 消息标识
 * @param _runId 运行主键
 */
function openMessageRunDetail(messageId: string, _runId?: number): void {
  const message = messages.value.find(item => item.id === messageId)
  if (message) {
    runner.restore(message)
  }
  runPanelOpen.value = true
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

onMounted(loadPublicAgent)
onBeforeUnmount(runner.stop)
</script>

<template>
  <main class="public-chat">
    <header class="public-chat__header">
      <div class="public-chat__brand">
        <span><Sparkles :size="17" /></span>
        <strong>HaozGPT</strong>
      </div>
      <div v-if="publicAgent" class="public-chat__agent">
        <h1>{{ publicAgent.name }}</h1>
        <small>发布版本 v{{ publicAgent.versionNo }}</small>
      </div>
      <button
        v-if="publicAgent"
        type="button"
        title="打开运行详情"
        aria-label="打开运行详情"
        @click="runPanelOpen = true"
      >
        <PanelRightOpen :size="18" />
      </button>
    </header>

    <section v-if="isLoading" class="public-chat__state" aria-live="polite">
      <LoaderCircle class="spin" :size="22" />
      <span>正在加载 Agent</span>
    </section>

    <section v-else-if="pageError && !publicAgent" class="public-chat__state" role="alert">
      <CircleAlert :size="24" />
      <strong>当前 Agent 不可用</strong>
      <span>{{ pageError }}</span>
      <button type="button" @click="loadPublicAgent">重试</button>
    </section>

    <div v-else-if="publicAgent" class="public-chat__workspace">
      <div class="public-chat__conversation">
        <ChatMessageList
          :messages="messages"
          :empty-title="publicAgent.name"
          :empty-description="publicAgent.openingMessage
            || publicAgent.description
            || '向我发送一条消息开始对话。'"
          @retry="retryMessage"
          @open-run-detail="openMessageRunDetail"
          @select-citation="openCitationSource"
        />
        <div
          v-if="!messages.length && publicAgent.suggestedQuestions.length"
          class="public-chat__suggestions"
        >
          <button
            v-for="(question, index) in publicAgent.suggestedQuestions"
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
        :run-id="runner.run.runId"
        :open="runDetailOpen"
        @close="runDetailOpen = false"
      />
    </div>
  </main>
</template>

<style scoped>
.public-chat {
  width: 100%;
  height: 100%;
  min-width: 0;
  min-height: 100dvh;
  display: grid;
  grid-template-rows: 58px minmax(0, 1fr);
  overflow: hidden;
  color: #21302e;
  background: #f7f9fc;
}

.public-chat__header {
  min-width: 0;
  display: grid;
  grid-template-columns: minmax(120px, 1fr) minmax(0, auto) minmax(120px, 1fr);
  align-items: center;
  gap: 14px;
  padding: 0 18px;
  background: #ffffff;
  border-bottom: 1px solid var(--color-line);
}

.public-chat__brand {
  display: flex;
  align-items: center;
  gap: 9px;
}

.public-chat__brand > span {
  width: 30px;
  height: 30px;
  display: grid;
  place-items: center;
  color: #123f39;
  background: #9ce8d8;
  border-radius: 7px;
}

.public-chat__brand strong {
  font-size: 13px;
}

.public-chat__agent {
  min-width: 0;
  text-align: center;
}

.public-chat__agent h1,
.public-chat__agent small {
  min-width: 0;
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.public-chat__agent h1 {
  margin: 0;
  color: var(--color-ink);
  font-size: 13px;
}

.public-chat__agent small {
  margin-top: 3px;
  color: var(--color-subtle);
  font-size: 9px;
}

.public-chat__header > button {
  width: 34px;
  height: 34px;
  display: none;
  place-items: center;
  justify-self: end;
  color: #596679;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}

.public-chat__state {
  display: grid;
  place-content: center;
  justify-items: center;
  gap: 10px;
  padding: 24px;
  color: #6b7976;
  text-align: center;
  font-size: 11px;
}

.public-chat__state strong {
  color: #2a3835;
  font-size: 15px;
}

.public-chat__state button {
  min-height: 34px;
  padding: 0 14px;
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 1px solid var(--color-accent-strong);
  border-radius: 6px;
  font-size: 11px;
  font-weight: 700;
}

.public-chat__workspace {
  position: relative;
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-columns: minmax(0, 1fr) 300px;
  overflow: hidden;
}

.public-chat__conversation {
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-rows: minmax(0, 1fr) auto;
}

@media (max-width: 1100px) {
  .public-chat__workspace {
    display: block;
  }

  .public-chat__conversation {
    height: 100%;
  }

  .public-chat__header > button {
    display: grid;
  }
}

@media (max-width: 620px) {
  .public-chat__header {
    grid-template-columns: 36px minmax(0, 1fr) 36px;
    padding: 0 12px;
  }

  .public-chat__brand strong {
    display: none;
  }
}
</style>
