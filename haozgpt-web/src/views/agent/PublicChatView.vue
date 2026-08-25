<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import {
  CircleAlert,
  LoaderCircle,
  PanelRightOpen,
  Sparkles,
  ThumbsDown,
  ThumbsUp,
} from '@lucide/vue'
import { ApiError, apiErrorMessage, apiRequest } from '../../api'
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
  versionNo?: number
  openingMessage?: string
  suggestedQuestions: string[]
  accessPolicy?: string
}

interface PublicAgentResponse extends Omit<PublicAgent, 'suggestedQuestions'> {
  suggestedQuestions?: unknown
}

interface PublicChannelResponse {
  channelKey: string
  name: string
  channelType: string
  agentId: number
  agentName: string
  description?: string
  welcomeMessage?: string
  suggestedQuestions?: unknown
  accessPolicy: string
}

interface PublicMessageResponse {
  id: number
  role: 'USER' | 'ASSISTANT'
  content: string
  createdAt?: string
  runId?: number
  citations?: ChatCitation[]
  status?: ChatMessage['status']
  durationMs?: number
  requestId?: string
}

interface PublicConversationResponse {
  id: number
  channelKey: string
  agentId: number
  agentName: string
  publicationVersion: number
  title: string
  sessionToken: string
  expiresAt: string
  welcomeMessage?: string
  suggestedQuestions?: unknown
  messages: PublicMessageResponse[]
  createdAt: string
  updatedAt: string
}

interface EmbedSessionResponse {
  channel: PublicChannelResponse
  conversation: PublicConversationResponse
  componentVersion?: string
}

interface StoredPublicSession {
  conversationId: number
  sessionToken: string
  expiresAt: string
}

type FeedbackType = 'LIKE' | 'DISLIKE'

const props = defineProps<{
  agentId?: number
  channelKey?: string
  embed?: boolean
}>()

const publicAgent = ref<PublicAgent>()
const conversation = ref<PublicConversationResponse>()
const messages = ref<ChatMessage[]>([])
const draftMessage = ref('')
const subjectDisplayName = ref('')
const pageError = ref('')
const isLoading = ref(true)
const isCreatingConversation = ref(false)
const awaitingIdentity = ref(false)
const runPanelOpen = ref(false)
const runDetailOpen = ref(false)
const sourceCitations = ref<ChatCitation[]>([])
const messageFeedback = ref<Record<string, FeedbackType>>({})
const feedbackSubmittingMessageId = ref<string>()
const runner = useAgentRun()
const sessionId = createPublicSessionId()
const identitySubjectKey = createPublicSessionId()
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
 * 将未知预设问题转换为非空字符串数组。
 *
 * @param value 原始预设问题
 * @return 可展示的预设问题
 */
function suggestedQuestions(value: unknown): string[] {
  return Array.isArray(value)
    ? value.filter(
      (question): question is string => typeof question === 'string',
    ).map(question => question.trim()).filter(Boolean)
    : []
}

/**
 * 生成当前渠道的本地会话存储键。
 *
 * @return 存储键；旧兼容页面不使用本地会话
 */
function publicSessionStorageKey(): string | undefined {
  return props.channelKey
    ? `haozgpt:public-session:${props.channelKey}`
    : undefined
}

/**
 * 读取仍在有效期内的本地公开会话。
 *
 * @return 可恢复会话
 */
function readStoredSession(): StoredPublicSession | undefined {
  const key = publicSessionStorageKey()
  if (!key) {
    return undefined
  }
  try {
    const value = JSON.parse(
      localStorage.getItem(key) ?? '',
    ) as Partial<StoredPublicSession>
    if (
      !Number.isSafeInteger(value.conversationId)
      || Number(value.conversationId) <= 0
      || typeof value.sessionToken !== 'string'
      || !value.sessionToken
      || typeof value.expiresAt !== 'string'
      || Date.parse(value.expiresAt) <= Date.now()
    ) {
      localStorage.removeItem(key)
      return undefined
    }
    return value as StoredPublicSession
  } catch {
    localStorage.removeItem(key)
    return undefined
  }
}

/**
 * 保存公开会话恢复凭证。
 *
 * @param detail 公开会话
 */
function storeSession(detail: PublicConversationResponse): void {
  const key = publicSessionStorageKey()
  if (!key) {
    return
  }
  localStorage.setItem(key, JSON.stringify({
    conversationId: detail.id,
    sessionToken: detail.sessionToken,
    expiresAt: detail.expiresAt,
  } satisfies StoredPublicSession))
}

/**
 * 清除当前渠道的本地会话恢复凭证。
 */
function clearStoredSession(): void {
  const key = publicSessionStorageKey()
  if (key) {
    localStorage.removeItem(key)
  }
}

/**
 * 将公开渠道安全配置转换为页面 Agent 信息。
 *
 * @param channel 渠道安全配置
 */
function applyChannel(channel: PublicChannelResponse): void {
  publicAgent.value = {
    agentId: channel.agentId,
    name: channel.agentName,
    description: channel.description,
    openingMessage: channel.welcomeMessage,
    suggestedQuestions: suggestedQuestions(channel.suggestedQuestions),
    accessPolicy: channel.accessPolicy,
  }
}

/**
 * 将服务端公开消息转换为共享聊天消息。
 *
 * @param message 服务端消息
 * @return 共享聊天消息
 */
function toChatMessage(message: PublicMessageResponse): ChatMessage {
  const status = message.role === 'USER' ? 'completed' : message.status ?? 'completed'
  const stoppedFallback = status === 'stopped' && message.content === '生成已停止'
  return {
    id: String(message.id),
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
 * 应用已创建或恢复的公开会话。
 *
 * @param detail 公开会话
 */
function applyConversation(detail: PublicConversationResponse): void {
  conversation.value = detail
  publicAgent.value = {
    agentId: detail.agentId,
    name: detail.agentName,
    versionNo: detail.publicationVersion,
    openingMessage: detail.welcomeMessage ?? publicAgent.value?.openingMessage,
    description: publicAgent.value?.description,
    suggestedQuestions: suggestedQuestions(detail.suggestedQuestions),
    accessPolicy: publicAgent.value?.accessPolicy,
  }
  const restoredMessages = detail.messages.map(toChatMessage)
  messages.value = restoredMessages
  storeSession(detail)
  runner.restore([...restoredMessages].reverse().find(message =>
    message.role === 'assistant'
    && (message.runId !== undefined || message.citations.length > 0)))
}

/**
 * 读取嵌入页面的父页面来源。
 *
 * @return 父页面 Origin
 */
function embedParentOrigin(): string | undefined {
  if (!props.embed || !document.referrer) {
    return undefined
  }
  try {
    return new URL(document.referrer).origin
  } catch {
    return undefined
  }
}

/**
 * 创建公开会话接口需要的安全请求头。
 *
 * @param sessionToken 当前公开会话令牌
 * @return 会话令牌和可选父页面来源
 */
function publicSessionHeaders(
  sessionToken: string,
): Record<string, string> {
  const parentOrigin = embedParentOrigin()
  return {
    'X-HaozGPT-Session-Token': sessionToken,
    ...(parentOrigin
      ? { 'X-HaozGPT-Parent-Origin': parentOrigin }
      : {}),
  }
}

/**
 * 创建匿名、轻身份或嵌入公开会话。
 */
async function createChannelConversation(): Promise<void> {
  if (!props.channelKey || isCreatingConversation.value) {
    return
  }
  isCreatingConversation.value = true
  pageError.value = ''
  try {
    const identityRequired = publicAgent.value?.accessPolicy === 'LIGHT_IDENTITY'
    const subjectName = subjectDisplayName.value.trim()
    if (identityRequired && !subjectName) {
      awaitingIdentity.value = true
      return
    }
    const body = {
      subjectKey: identityRequired ? identitySubjectKey : null,
      subjectDisplayName: identityRequired ? subjectName : null,
    }
    const detail = props.embed
      ? (await apiRequest<EmbedSessionResponse>(
          `/api/public/v1/embed/${props.channelKey}/session`,
          {
            method: 'POST',
            body: JSON.stringify({
              ...body,
              componentVersion: '1.0.0',
              parentOrigin: embedParentOrigin(),
            }),
          },
        )).conversation
      : await apiRequest<PublicConversationResponse>(
          `/api/public/v1/channels/${props.channelKey}/conversations`,
          {
            method: 'POST',
            body: JSON.stringify(body),
          },
        )
    awaitingIdentity.value = false
    applyConversation(detail)
    notifyEmbedReady()
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法创建公开会话')
  } finally {
    isCreatingConversation.value = false
  }
}

/**
 * 使用本地凭证恢复公开会话。
 *
 * @param stored 本地会话凭证
 */
async function restoreChannelConversation(
  stored: StoredPublicSession,
): Promise<void> {
  if (!props.channelKey) {
    return
  }
  const detail = await apiRequest<PublicConversationResponse>(
    `/api/public/v1/channels/${props.channelKey}`
      + `/conversations/${stored.conversationId}`,
    {
      headers: publicSessionHeaders(stored.sessionToken),
    },
  )
  applyConversation(detail)
  notifyEmbedReady()
}

/**
 * 查询公开 Agent 或渠道并准备会话。
 */
async function loadPublicAgent(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  try {
    if (!props.channelKey) {
      const response = await apiRequest<PublicAgentResponse>(
        `/api/public/v1/chat/${props.agentId}`,
      )
      publicAgent.value = normalizePublicAgent(response)
      return
    }
    const parentOrigin = embedParentOrigin()
    const channel = await apiRequest<PublicChannelResponse>(
      `/api/public/v1/channels/${props.channelKey}`,
      parentOrigin
        ? { headers: { 'X-HaozGPT-Parent-Origin': parentOrigin } }
        : {},
    )
    applyChannel(channel)
    const stored = readStoredSession()
    if (stored) {
      try {
        await restoreChannelConversation(stored)
        return
      } catch (error) {
        if (!(error instanceof ApiError) || ![401, 404].includes(error.status)) {
          throw error
        }
        clearStoredSession()
      }
    }
    if (channel.accessPolicy === 'LIGHT_IDENTITY') {
      awaitingIdentity.value = true
      return
    }
    await createChannelConversation()
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法连接公开聊天服务')
  } finally {
    isLoading.value = false
  }
}

/**
 * 刷新当前公开会话的服务端消息。
 */
async function refreshChannelConversation(): Promise<void> {
  const detail = conversation.value
  if (!props.channelKey || !detail) {
    return
  }
  try {
    await restoreChannelConversation({
      conversationId: detail.id,
      sessionToken: detail.sessionToken,
      expiresAt: detail.expiresAt,
    })
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法刷新公开会话')
  }
}

/**
 * 在渠道会话中执行发送或重新生成。
 *
 * @param content 当前展示的用户问题
 * @param endpoint SSE 地址
 * @param body 请求体
 */
async function runChannelConversation(
  content: string,
  endpoint: string,
  body: Record<string, unknown>,
): Promise<void> {
  const detail = conversation.value
  if (!detail || runner.isRunning.value) {
    return
  }
  messageSequence += 1
  messages.value.push({
    id: `public-user-${messageSequence}`,
    role: 'user',
    content,
    status: 'completed',
    citations: [],
  })
  messageSequence += 1
  const assistantMessage = createAssistantMessage(`public-assistant-${messageSequence}`)
  messages.value.push(assistantMessage)
  sourceCitations.value = []
  runDetailOpen.value = false
  await runner.start({
    endpoint,
    body,
    headers: {
      ...publicSessionHeaders(detail.sessionToken),
    },
    assistantMessage,
    credentials: 'omit',
  })
  await refreshChannelConversation()
}

/**
 * 通知父页面嵌入聊天已经准备完成。
 */
function notifyEmbedReady(): void {
  const parentOrigin = embedParentOrigin()
  if (!parentOrigin || window.parent === window) {
    return
  }
  window.parent.postMessage({
    type: 'haozgpt:embed:ready',
    channelKey: props.channelKey,
  }, parentOrigin)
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
  if (props.channelKey && conversation.value) {
    await runChannelConversation(
      content,
      `/api/public/v1/channels/${props.channelKey}`
        + `/conversations/${conversation.value.id}/runs`,
      { message: content },
    )
    return
  }
  if (props.agentId === undefined) {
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
 * 使用服务端重新生成接口或旧公开入口重试。
 *
 * @param messageId 助手消息标识
 */
async function retryMessage(messageId: string): Promise<void> {
  const failedIndex = messages.value.findIndex(message => message.id === messageId)
  const userMessage = failedIndex > 0 ? messages.value[failedIndex - 1] : undefined
  if (
    props.channelKey
    && conversation.value
    && /^[1-9]\d*$/.test(messageId)
    && userMessage?.role === 'user'
  ) {
    await runChannelConversation(
      userMessage.content,
      `/api/public/v1/channels/${props.channelKey}`
        + `/conversations/${conversation.value.id}`
        + `/messages/${messageId}/regenerate`,
      {},
    )
  } else if (userMessage?.role === 'user') {
    await sendMessage(userMessage.content)
  }
}

/**
 * 先请求服务端取消当前运行，再关闭浏览器事件流。
 */
async function stopRun(): Promise<void> {
  const detail = conversation.value
  const runId = runner.run.runId
  if (!props.channelKey || !detail || runId === undefined) {
    await runner.stop()
    return
  }
  try {
    await runner.stop(() => apiRequest(
      `/api/public/v1/channels/${props.channelKey}`
        + `/conversations/${detail.id}/runs/${runId}/stop`,
      {
        method: 'POST',
        headers: publicSessionHeaders(detail.sessionToken),
      },
    ))
  } catch (error) {
    pageError.value = apiErrorMessage(error, '停止生成失败')
  }
}

/**
 * 判断当前渠道消息是否可以提交反馈。
 *
 * @param message 助手消息
 * @return 是否显示反馈操作
 */
function canSubmitFeedback(message: ChatMessage): boolean {
  return Boolean(
    props.channelKey
    && conversation.value
    && message.role === 'assistant'
    && message.status === 'completed'
    && /^[1-9]\d*$/.test(message.id),
  )
}

/**
 * 为当前公开会话中的助手消息提交反馈。
 *
 * @param messageId 助手消息主键
 * @param feedbackType 反馈类型
 */
async function submitFeedback(
  messageId: string,
  feedbackType: FeedbackType,
): Promise<void> {
  const detail = conversation.value
  if (
    !detail
    || feedbackSubmittingMessageId.value
    || messageFeedback.value[messageId] === feedbackType
  ) {
    return
  }
  feedbackSubmittingMessageId.value = messageId
  pageError.value = ''
  try {
    await apiRequest(`/api/public/v1/messages/${messageId}/feedback`, {
      method: 'PUT',
      headers: publicSessionHeaders(detail.sessionToken),
      body: JSON.stringify({
        feedbackType,
        category: null,
        content: null,
      }),
    })
    messageFeedback.value = {
      ...messageFeedback.value,
      [messageId]: feedbackType,
    }
  } catch (error) {
    pageError.value = apiErrorMessage(error, '反馈提交失败')
  } finally {
    feedbackSubmittingMessageId.value = undefined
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
onBeforeUnmount(() => {
  void runner.stop()
})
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
        <small v-if="publicAgent.versionNo">发布版本 v{{ publicAgent.versionNo }}</small>
        <small v-else>公开咨询</small>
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

    <section
      v-else-if="publicAgent && awaitingIdentity && !conversation"
      class="public-chat__identity"
    >
      <form
        data-testid="public-identity-form"
        @submit.prevent="createChannelConversation"
      >
        <span><Sparkles :size="20" /></span>
        <h2>{{ publicAgent.name }}</h2>
        <p>请输入称呼后开始咨询</p>
        <label>
          <span>称呼</span>
          <input
            v-model="subjectDisplayName"
            name="subjectDisplayName"
            maxlength="100"
            autocomplete="name"
            placeholder="例如：张三"
            :disabled="isCreatingConversation"
          >
        </label>
        <button
          type="submit"
          :disabled="!subjectDisplayName.trim() || isCreatingConversation"
        >
          <LoaderCircle v-if="isCreatingConversation" class="spin" :size="15" />
          开始咨询
        </button>
        <small v-if="pageError" role="alert">{{ pageError }}</small>
      </form>
    </section>

    <div v-else-if="publicAgent" class="public-chat__workspace">
      <div class="public-chat__conversation">
        <div v-if="pageError" class="public-chat__notice" role="alert">
          {{ pageError }}
        </div>
        <ChatMessageList
          :messages="messages"
          :empty-title="publicAgent.name"
          :empty-description="publicAgent.openingMessage
            || publicAgent.description
            || '向我发送一条消息开始对话。'"
          @retry="retryMessage"
          @open-run-detail="openMessageRunDetail"
          @select-citation="openCitationSource"
        >
          <template #assistant-actions="{ message }">
            <template v-if="canSubmitFeedback(message)">
              <button
                type="button"
                class="public-feedback-action"
                :class="{
                  'public-feedback-action--selected':
                    messageFeedback[message.id] === 'LIKE',
                }"
                :data-testid="`like-message-${message.id}`"
                title="点赞"
                aria-label="点赞"
                :aria-pressed="messageFeedback[message.id] === 'LIKE'"
                :disabled="feedbackSubmittingMessageId === message.id"
                @click="submitFeedback(message.id, 'LIKE')"
              >
                <ThumbsUp :size="13" />
              </button>
              <button
                type="button"
                class="public-feedback-action"
                :class="{
                  'public-feedback-action--selected':
                    messageFeedback[message.id] === 'DISLIKE',
                }"
                :data-testid="`dislike-message-${message.id}`"
                title="点踩"
                aria-label="点踩"
                :aria-pressed="messageFeedback[message.id] === 'DISLIKE'"
                :disabled="feedbackSubmittingMessageId === message.id"
                @click="submitFeedback(message.id, 'DISLIKE')"
              >
                <ThumbsDown :size="13" />
              </button>
            </template>
          </template>
        </ChatMessageList>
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
          :disabled="Boolean(props.channelKey && !conversation)"
          @send="sendMessage"
          @stop="stopRun"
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

.public-chat__identity {
  display: grid;
  place-items: center;
  padding: 24px;
}

.public-chat__identity form {
  width: min(360px, 100%);
  display: grid;
  gap: 14px;
  padding: 28px;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 8px;
  box-shadow: 0 12px 32px rgba(31, 48, 75, 0.08);
}

.public-chat__identity form > span {
  width: 42px;
  height: 42px;
  display: grid;
  place-items: center;
  color: #123f39;
  background: #9ce8d8;
  border-radius: 8px;
}

.public-chat__identity h2,
.public-chat__identity p {
  margin: 0;
}

.public-chat__identity h2 {
  color: var(--color-ink);
  font-size: 18px;
}

.public-chat__identity p,
.public-chat__identity label > span,
.public-chat__identity small {
  color: var(--color-muted);
  font-size: 11px;
}

.public-chat__identity label {
  display: grid;
  gap: 7px;
}

.public-chat__identity input {
  width: 100%;
  height: 40px;
  padding: 0 11px;
  color: var(--color-ink);
  background: #ffffff;
  border: 1px solid #d4dce8;
  border-radius: 6px;
}

.public-chat__identity button {
  min-height: 40px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 1px solid var(--color-accent-strong);
  border-radius: 6px;
  font-weight: 700;
}

.public-chat__identity button:disabled {
  color: #8c96a6;
  background: #e9edf3;
  border-color: #dde3ec;
}

.public-chat__notice {
  padding: 8px 18px;
  color: #8a3a34;
  background: #fff4f2;
  border-bottom: 1px solid #f0d4cf;
  font-size: 11px;
}

.public-chat__conversation {
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-rows: minmax(0, 1fr) auto auto;
}

.public-chat__suggestions {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 7px;
  padding: 0 18px 10px;
}

.public-chat__suggestions button {
  min-height: 30px;
  max-width: min(320px, 100%);
  padding: 0 10px;
  overflow: hidden;
  color: #40516c;
  background: #ffffff;
  border: 1px solid #d9e1ec;
  border-radius: 6px;
  font-size: 10px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.public-feedback-action--selected {
  color: #17685f;
  background: #e3f4f0;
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
