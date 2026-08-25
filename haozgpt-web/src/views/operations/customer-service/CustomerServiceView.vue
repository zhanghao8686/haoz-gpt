<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  Bot,
  ChevronLeft,
  ChevronRight,
  CircleAlert,
  CircleStop,
  Headphones,
  LoaderCircle,
  MessageSquareText,
  NotebookPen,
  RefreshCw,
  Send,
  Sparkles,
  UserCheck,
} from '@lucide/vue'
import { apiErrorMessage, apiRequest } from '../../../api'
import { renderSafeMarkdown } from '../../../composables/useAgentRun'

interface CustomerConversation {
  id: number
  agentId: number
  agentName: string
  channelId: number | null
  title: string
  subjectDisplayName: string
  serviceStatus: string
  assignedUserId: number | null
  updatedAt: string
}

interface CustomerMessage {
  id: number
  role: string
  content: string
  senderUserId: number | null
  createdAt: string
}

interface ServiceRecord {
  id: number
  conversationId: number
  actionType: string
  operatorUserId: number | null
  fromStatus: string | null
  toStatus: string | null
  note: string | null
  metadata: Record<string, unknown>
  createdAt: string
}

interface ConversationDetail {
  conversation: CustomerConversation
  messages: CustomerMessage[]
  records: ServiceRecord[]
}

const conversations = ref<CustomerConversation[]>([])
const selectedConversationId = ref<number>()
const detail = ref<ConversationDetail>()
const statusFilter = ref('')
const conversationPage = ref(1)
const conversationTotalPages = ref(0)
const messageDraft = ref('')
const noteDraft = ref('')
const isLoading = ref(false)
const isDetailLoading = ref(false)
const actionName = ref('')
const pageError = ref('')
const actionError = ref('')

const selectedConversation = computed(() =>
  detail.value?.conversation
  ?? conversations.value.find(item => item.id === selectedConversationId.value))

/**
 * 返回客服状态的中文名称。
 *
 * @param status 客服状态
 * @return 中文状态
 */
function statusLabel(status: string): string {
  return {
    BOT: '机器人服务',
    WAITING_HUMAN: '等待人工',
    HUMAN: '人工接管',
    ENDED: '服务结束',
  }[status] ?? status
}

/**
 * 返回客服动作的中文名称。
 *
 * @param actionType 动作类型
 * @return 中文动作
 */
function actionLabel(actionType: string): string {
  return {
    TRANSFER_REQUESTED: '转入人工队列',
    CLAIMED: '客服接管',
    RELEASED: '恢复机器人',
    ENDED: '结束服务',
    NOTE_ADDED: '添加备注',
    MESSAGE_SENT: '发送人工回复',
    RECOMMENDATION_GENERATED: '生成推荐草稿',
  }[actionType] ?? actionType
}

/**
 * 格式化客服时间。
 *
 * @param value ISO 时间
 * @return 本地时间
 */
function formatTime(value: string): string {
  return new Intl.DateTimeFormat('zh-CN', {
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
  }).format(new Date(value))
}

/**
 * 安全渲染客服消息中的 Markdown。
 *
 * @param content 消息正文
 * @return 已净化 HTML
 */
function messageHtml(content: string): string {
  return renderSafeMarkdown(content)
}

/**
 * 查询客服会话队列。
 */
async function loadConversations(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  const query = new URLSearchParams({
    page: String(conversationPage.value),
    size: '50',
  })
  if (statusFilter.value) {
    query.set('status', statusFilter.value)
  }
  try {
    const page = await apiRequest<{ items: CustomerConversation[]; total: number }>(
      `/api/admin/v1/customer-service/conversations?${query}`,
    )
    conversations.value = page.items
    conversationTotalPages.value = Math.ceil(page.total / 50)
    if (!page.items.length) {
      selectedConversationId.value = undefined
      detail.value = undefined
      return
    }
    if (!page.items.some(item => item.id === selectedConversationId.value)) {
      selectedConversationId.value = page.items[0].id
    }
    const conversationId = selectedConversationId.value
    if (conversationId) {
      await loadDetail(conversationId)
    }
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载人工客服会话')
  } finally {
    isLoading.value = false
  }
}

/**
 * 按新状态筛选客服会话。
 */
async function applyStatusFilter(): Promise<void> {
  conversationPage.value = 1
  await loadConversations()
}

/**
 * 切换客服会话分页。
 *
 * @param page 目标页码
 */
async function changeConversationPage(page: number): Promise<void> {
  if (page < 1 || page > conversationTotalPages.value) {
    return
  }
  conversationPage.value = page
  await loadConversations()
}

/**
 * 查询指定客服会话详情。
 *
 * @param conversationId 会话主键
 */
async function loadDetail(conversationId: number): Promise<void> {
  isDetailLoading.value = true
  actionError.value = ''
  try {
    detail.value = await apiRequest<ConversationDetail>(
      `/api/admin/v1/customer-service/conversations/${conversationId}`,
    )
  } catch (error) {
    actionError.value = apiErrorMessage(error, '无法加载客服会话详情')
  } finally {
    isDetailLoading.value = false
  }
}

/**
 * 切换当前客服会话。
 *
 * @param conversationId 会话主键
 */
async function selectConversation(conversationId: number): Promise<void> {
  selectedConversationId.value = conversationId
  messageDraft.value = ''
  noteDraft.value = ''
  await loadDetail(conversationId)
}

/**
 * 执行一次客服状态操作并刷新详情。
 *
 * @param operation 操作名称
 * @param suffix 接口后缀
 */
async function transitionConversation(
  operation: string,
  suffix: string,
): Promise<void> {
  if (!selectedConversationId.value) {
    return
  }
  actionName.value = operation
  actionError.value = ''
  try {
    const conversation = await apiRequest<CustomerConversation>(
      `/api/admin/v1/customer-service/conversations/${selectedConversationId.value}/${suffix}`,
      { method: 'POST' },
    )
    conversations.value = conversations.value.map(item =>
      item.id === conversation.id ? conversation : item)
    if (detail.value) {
      detail.value = { ...detail.value, conversation }
    }
    await loadDetail(conversation.id)
  } catch (error) {
    actionError.value = apiErrorMessage(error, `${operation}失败`)
  } finally {
    actionName.value = ''
  }
}

/**
 * 接管当前等待会话。
 */
async function claimConversation(): Promise<void> {
  await transitionConversation('接管会话', 'claim')
}

/**
 * 释放当前人工会话并恢复机器人。
 */
async function releaseConversation(): Promise<void> {
  if (window.confirm('确认释放当前会话并恢复机器人服务？')) {
    await transitionConversation('释放会话', 'release')
  }
}

/**
 * 结束当前客服会话。
 */
async function endConversation(): Promise<void> {
  if (window.confirm('确认结束当前客服会话？')) {
    await transitionConversation('结束会话', 'end')
  }
}

/**
 * 生成推荐回复草稿。
 */
async function recommendReply(): Promise<void> {
  if (!selectedConversationId.value) {
    return
  }
  actionName.value = '生成推荐草稿'
  actionError.value = ''
  try {
    const result = await apiRequest<{ draft: string }>(
      `/api/admin/v1/customer-service/conversations/${selectedConversationId.value}/recommendations`,
      { method: 'POST' },
    )
    messageDraft.value = result.draft
  } catch (error) {
    actionError.value = apiErrorMessage(error, '无法生成推荐回复')
  } finally {
    actionName.value = ''
  }
}

/**
 * 发送人工客服回复。
 */
async function sendMessage(): Promise<void> {
  const content = messageDraft.value.trim()
  if (!selectedConversationId.value || !content || !detail.value) {
    return
  }
  actionName.value = '发送回复'
  actionError.value = ''
  try {
    const message = await apiRequest<CustomerMessage>(
      `/api/admin/v1/customer-service/conversations/${selectedConversationId.value}/messages`,
      {
        method: 'POST',
        body: JSON.stringify({ content }),
      },
    )
    detail.value.messages.push(message)
    messageDraft.value = ''
  } catch (error) {
    actionError.value = apiErrorMessage(error, '无法发送人工回复')
  } finally {
    actionName.value = ''
  }
}

/**
 * 添加客服备注。
 */
async function addNote(): Promise<void> {
  const note = noteDraft.value.trim()
  if (!selectedConversationId.value || !note || !detail.value) {
    return
  }
  actionName.value = '添加备注'
  actionError.value = ''
  try {
    const record = await apiRequest<ServiceRecord>(
      `/api/admin/v1/customer-service/conversations/${selectedConversationId.value}/notes`,
      {
        method: 'POST',
        body: JSON.stringify({ note }),
      },
    )
    detail.value.records.push(record)
    noteDraft.value = ''
  } catch (error) {
    actionError.value = apiErrorMessage(error, '无法添加客服备注')
  } finally {
    actionName.value = ''
  }
}

onMounted(loadConversations)
</script>

<template>
  <section class="customer-service">
    <header class="customer-service__header">
      <div>
        <Headphones :size="19" />
        <div>
          <h1>人工客服</h1>
          <p>处理等待接管与人工服务中的咨询</p>
        </div>
      </div>
      <button
        type="button"
        title="刷新客服队列"
        aria-label="刷新客服队列"
        :disabled="isLoading"
        @click="loadConversations"
      >
        <RefreshCw :class="{ spin: isLoading }" :size="16" />
      </button>
    </header>

    <div class="customer-service__toolbar">
      <label>
        服务状态
        <select v-model="statusFilter" @change="applyStatusFilter">
          <option value="">当前客服队列</option>
          <option value="WAITING_HUMAN">等待人工</option>
          <option value="HUMAN">人工接管</option>
          <option value="BOT">机器人服务</option>
          <option value="ENDED">服务结束</option>
        </select>
      </label>
      <footer
        v-if="conversationTotalPages > 1"
        class="customer-service__pagination"
      >
        <span>第 {{ conversationPage }} / {{ conversationTotalPages }} 页</span>
        <button
          type="button"
          title="上一页客服会话"
          aria-label="上一页客服会话"
          :disabled="conversationPage <= 1"
          @click="changeConversationPage(conversationPage - 1)"
        >
          <ChevronLeft :size="15" />
        </button>
        <button
          type="button"
          data-testid="customer-service-next"
          title="下一页客服会话"
          aria-label="下一页客服会话"
          :disabled="conversationPage >= conversationTotalPages"
          @click="changeConversationPage(conversationPage + 1)"
        >
          <ChevronRight :size="15" />
        </button>
      </footer>
    </div>

    <p v-if="pageError" class="customer-service__error" role="alert">
      <CircleAlert :size="16" />
      {{ pageError }}
    </p>

    <div v-if="isLoading && !conversations.length" class="customer-service__state">
      <LoaderCircle class="spin" :size="20" />
      正在加载客服队列
    </div>

    <div v-else-if="!conversations.length" class="customer-service__state">
      <Headphones :size="24" />
      <strong>当前没有客服会话</strong>
    </div>

    <div v-else class="customer-service__workspace">
      <aside class="conversation-list" aria-label="客服会话列表">
        <button
          v-for="conversation in conversations"
          :key="conversation.id"
          type="button"
          :class="{ 'conversation-list__item--active': conversation.id === selectedConversationId }"
          @click="selectConversation(conversation.id)"
        >
          <span>
            <strong>{{ conversation.title }}</strong>
            <small>{{ conversation.subjectDisplayName }} · {{ conversation.agentName }}</small>
          </span>
          <em :class="`status status--${conversation.serviceStatus.toLowerCase()}`">
            {{ statusLabel(conversation.serviceStatus) }}
          </em>
          <time>{{ formatTime(conversation.updatedAt) }}</time>
        </button>
      </aside>

      <main class="conversation-detail">
        <div v-if="isDetailLoading && !detail" class="customer-service__state">
          <LoaderCircle class="spin" :size="20" />
          正在加载会话
        </div>

        <template v-else-if="detail && selectedConversation">
          <header class="conversation-detail__header">
            <div>
              <h2>{{ selectedConversation.title }}</h2>
              <p>
                {{ selectedConversation.subjectDisplayName }}
                · {{ selectedConversation.agentName }}
                · #{{ selectedConversation.id }}
              </p>
            </div>
            <span :class="`status status--${selectedConversation.serviceStatus.toLowerCase()}`">
              {{ statusLabel(selectedConversation.serviceStatus) }}
            </span>
            <div class="conversation-detail__actions">
              <button
                v-if="selectedConversation.serviceStatus === 'WAITING_HUMAN'"
                type="button"
                :data-testid="`claim-conversation-${selectedConversation.id}`"
                :disabled="Boolean(actionName)"
                @click="claimConversation"
              >
                <UserCheck :size="15" />
                接管
              </button>
              <button
                v-if="selectedConversation.serviceStatus === 'HUMAN'"
                type="button"
                :data-testid="`recommend-conversation-${selectedConversation.id}`"
                :disabled="Boolean(actionName)"
                @click="recommendReply"
              >
                <Sparkles :size="15" />
                推荐草稿
              </button>
              <button
                v-if="selectedConversation.serviceStatus === 'HUMAN'"
                type="button"
                :data-testid="`release-conversation-${selectedConversation.id}`"
                :disabled="Boolean(actionName)"
                @click="releaseConversation"
              >
                <Bot :size="15" />
                释放
              </button>
              <button
                v-if="['WAITING_HUMAN', 'HUMAN'].includes(selectedConversation.serviceStatus)"
                type="button"
                :data-testid="`end-conversation-${selectedConversation.id}`"
                :disabled="Boolean(actionName)"
                @click="endConversation"
              >
                <CircleStop :size="15" />
                结束
              </button>
            </div>
          </header>

          <p v-if="actionError" class="customer-service__error" role="alert">
            <CircleAlert :size="16" />
            {{ actionError }}
          </p>

          <div class="conversation-detail__body">
            <section class="customer-messages" aria-label="客服消息">
              <article
                v-for="message in detail.messages"
                :key="message.id"
                :class="`customer-message customer-message--${message.role.toLowerCase()}`"
              >
                <header>
                  <strong>
                    {{ message.role === 'USER' ? selectedConversation.subjectDisplayName
                      : message.role === 'HUMAN' ? '人工客服' : selectedConversation.agentName }}
                  </strong>
                  <time>{{ formatTime(message.createdAt) }}</time>
                </header>
                <div v-html="messageHtml(message.content)" />
              </article>
              <div v-if="!detail.messages.length" class="customer-service__state">
                暂无会话消息
              </div>
            </section>

            <aside class="service-timeline">
              <h3>服务时间线</h3>
              <ol>
                <li v-for="record in detail.records" :key="record.id">
                  <span><MessageSquareText :size="13" /></span>
                  <div>
                    <strong>{{ actionLabel(record.actionType) }}</strong>
                    <p v-if="record.note">{{ record.note }}</p>
                    <small>{{ formatTime(record.createdAt) }}</small>
                  </div>
                </li>
              </ol>
              <div v-if="!detail.records.length" class="service-timeline__empty">
                暂无服务记录
              </div>
            </aside>
          </div>

          <div class="conversation-detail__composer">
            <form
              data-testid="customer-message-form"
              @submit.prevent="sendMessage"
            >
              <label>
                人工回复
                <textarea
                  v-model="messageDraft"
                  name="customerMessage"
                  rows="3"
                  maxlength="20000"
                  :disabled="selectedConversation.serviceStatus !== 'HUMAN'"
                  :placeholder="selectedConversation.serviceStatus === 'HUMAN'
                    ? '输入回复，推荐内容只会作为可编辑草稿'
                    : '接管会话后可发送人工回复'"
                />
              </label>
              <button
                type="submit"
                title="发送人工回复"
                aria-label="发送人工回复"
                :disabled="selectedConversation.serviceStatus !== 'HUMAN'
                  || !messageDraft.trim()
                  || Boolean(actionName)"
              >
                <Send :size="16" />
              </button>
            </form>

            <form
              data-testid="customer-note-form"
              @submit.prevent="addNote"
            >
              <label>
                客服备注
                <textarea
                  v-model="noteDraft"
                  name="customerNote"
                  rows="3"
                  maxlength="20000"
                  :disabled="selectedConversation.serviceStatus === 'ENDED'"
                  placeholder="追加内部服务备注"
                />
              </label>
              <button
                type="submit"
                title="添加客服备注"
                aria-label="添加客服备注"
                :disabled="selectedConversation.serviceStatus === 'ENDED'
                  || !noteDraft.trim()
                  || Boolean(actionName)"
              >
                <NotebookPen :size="16" />
              </button>
            </form>
          </div>
        </template>
      </main>
    </div>
  </section>
</template>

<style scoped>
.customer-service {
  min-width: 0;
  min-height: 100%;
  display: flex;
  flex-direction: column;
  padding: 20px;
}

.customer-service__header,
.customer-service__header > div,
.conversation-detail__header,
.conversation-detail__actions {
  display: flex;
  align-items: center;
}

.customer-service__header {
  justify-content: space-between;
  gap: 14px;
  margin-bottom: 12px;
}

.customer-service__header > div {
  gap: 9px;
}

.customer-service__header h1,
.conversation-detail__header h2,
.service-timeline h3 {
  margin: 0;
  color: var(--color-ink);
}

.customer-service__header h1 {
  font-size: 18px;
}

.customer-service__header p,
.conversation-detail__header p {
  margin: 3px 0 0;
  color: var(--color-subtle);
  font-size: 10px;
}

.customer-service__header > button {
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  color: #596579;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}

.customer-service__toolbar {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
}

.customer-service__toolbar label {
  display: grid;
  gap: 5px;
  color: #667085;
  font-size: 9px;
  font-weight: 700;
}

.customer-service__toolbar select {
  height: 34px;
  padding: 0 30px 0 9px;
  color: var(--color-ink);
  background: #ffffff;
  border: 1px solid #d9e0ea;
  border-radius: 5px;
  font-size: 10px;
}

.customer-service__pagination {
  display: flex;
  align-items: center;
  gap: 7px;
  color: #667085;
  font-size: 9px;
}

.customer-service__pagination button {
  width: 31px;
  height: 31px;
  display: grid;
  place-items: center;
  padding: 0;
  color: #657286;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 5px;
}

.customer-service__workspace {
  min-width: 0;
  min-height: 620px;
  flex: 1;
  display: grid;
  grid-template-columns: 250px minmax(0, 1fr);
  overflow: hidden;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
}

.conversation-list {
  min-width: 0;
  overflow-y: auto;
  border-right: 1px solid var(--color-line);
}

.conversation-list > button {
  width: 100%;
  min-height: 84px;
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: 7px 8px;
  padding: 12px;
  color: inherit;
  background: #ffffff;
  border: 0;
  border-bottom: 1px solid #edf0f5;
  text-align: left;
}

.conversation-list > button:hover,
.conversation-list__item--active {
  background: #f5f8fd !important;
}

.conversation-list span,
.conversation-list strong,
.conversation-list small {
  min-width: 0;
  display: block;
}

.conversation-list strong {
  overflow: hidden;
  color: var(--color-ink);
  font-size: 11px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.conversation-list small {
  margin-top: 5px;
  overflow: hidden;
  color: #748095;
  font-size: 9px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.conversation-list time {
  color: #98a2b3;
  font-size: 8px;
}

.status {
  min-width: max-content;
  padding: 3px 6px;
  color: #4b5565;
  background: #f1f3f6;
  border-radius: 4px;
  font-size: 8px;
  font-style: normal;
  font-weight: 700;
}

.status--waiting_human {
  color: #8a5700;
  background: #fff6dd;
}

.status--human {
  color: #155b48;
  background: #e9f8f2;
}

.status--bot {
  color: #255fd6;
  background: #eef3ff;
}

.status--ended {
  color: #7b3540;
  background: #fff0f1;
}

.conversation-detail {
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.conversation-detail__header {
  min-height: 68px;
  gap: 12px;
  padding: 12px 16px;
  border-bottom: 1px solid var(--color-line);
}

.conversation-detail__header > div:first-child {
  min-width: 0;
  flex: 1;
}

.conversation-detail__header h2 {
  overflow: hidden;
  font-size: 14px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.conversation-detail__actions {
  gap: 6px;
}

.conversation-detail__actions button {
  min-height: 31px;
  display: flex;
  align-items: center;
  gap: 5px;
  padding: 0 9px;
  color: #40506a;
  background: #ffffff;
  border: 1px solid #d9e0ea;
  border-radius: 5px;
  font-size: 9px;
  font-weight: 700;
}

.conversation-detail__body {
  min-width: 0;
  min-height: 0;
  flex: 1;
  display: grid;
  grid-template-columns: minmax(0, 1fr) 220px;
  overflow: hidden;
}

.customer-messages {
  min-width: 0;
  overflow-y: auto;
  padding: 16px;
  background: #fafbfc;
}

.customer-message {
  max-width: 78%;
  margin-bottom: 12px;
  padding: 10px 12px;
  color: #344054;
  background: #ffffff;
  border: 1px solid #e3e8ef;
  border-radius: 6px;
  font-size: 10px;
  line-height: 1.6;
}

.customer-message--user {
  margin-left: auto;
  background: #eef3ff;
  border-color: #d5e1fb;
}

.customer-message--human {
  border-left: 3px solid #2b8a6e;
}

.customer-message header {
  display: flex;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 6px;
  color: #667085;
  font-size: 8px;
}

.customer-message :deep(p) {
  margin: 0;
}

.service-timeline {
  min-width: 0;
  overflow-y: auto;
  padding: 14px;
  border-left: 1px solid var(--color-line);
}

.service-timeline h3 {
  font-size: 11px;
}

.service-timeline ol {
  margin: 14px 0 0;
  padding: 0;
  list-style: none;
}

.service-timeline li {
  display: grid;
  grid-template-columns: 24px minmax(0, 1fr);
  gap: 8px;
  margin-bottom: 14px;
}

.service-timeline li > span {
  width: 24px;
  height: 24px;
  display: grid;
  place-items: center;
  color: #526581;
  background: #f0f3f8;
  border-radius: 50%;
}

.service-timeline li strong,
.service-timeline li small,
.service-timeline li p {
  display: block;
}

.service-timeline li strong {
  color: #475467;
  font-size: 9px;
}

.service-timeline li p {
  margin: 4px 0;
  color: #667085;
  font-size: 9px;
  line-height: 1.45;
}

.service-timeline li small,
.service-timeline__empty {
  color: #98a2b3;
  font-size: 8px;
}

.conversation-detail__composer {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(240px, 0.6fr);
  gap: 12px;
  padding: 12px 16px;
  border-top: 1px solid var(--color-line);
}

.conversation-detail__composer form {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 34px;
  align-items: end;
  gap: 8px;
}

.conversation-detail__composer label {
  display: grid;
  gap: 5px;
  color: #667085;
  font-size: 9px;
  font-weight: 700;
}

.conversation-detail__composer textarea {
  min-width: 0;
  resize: vertical;
  padding: 8px 9px;
  color: var(--color-ink);
  background: #ffffff;
  border: 1px solid #d9e0ea;
  border-radius: 5px;
  font: inherit;
  font-size: 10px;
}

.conversation-detail__composer button {
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 0;
  border-radius: 5px;
}

.customer-service__state,
.customer-service__error {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: 80px;
  color: #667085;
  font-size: 10px;
}

.customer-service__state {
  flex-direction: column;
}

.customer-service__error {
  min-height: 0;
  justify-content: flex-start;
  margin: 0 0 12px;
  padding: 10px 12px;
  color: #8e2e27;
  background: #fff7f5;
  border: 1px solid #f0d4cf;
  border-radius: 6px;
}

button:disabled,
textarea:disabled {
  cursor: not-allowed;
  opacity: 0.55;
}

@media (max-width: 980px) {
  .customer-service__workspace {
    grid-template-columns: 210px minmax(0, 1fr);
  }

  .conversation-detail__body {
    grid-template-columns: 1fr;
    overflow-y: auto;
  }

  .customer-messages,
  .service-timeline {
    overflow: visible;
  }

  .service-timeline {
    border-top: 1px solid var(--color-line);
    border-left: 0;
  }

  .conversation-detail__composer {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 680px) {
  .customer-service {
    padding: 12px;
  }

  .customer-service__toolbar {
    align-items: stretch;
    flex-direction: column;
  }

  .customer-service__pagination {
    justify-content: flex-end;
  }

  .customer-service__workspace {
    min-height: 0;
    grid-template-columns: 1fr;
    overflow: visible;
  }

  .conversation-list {
    max-height: 220px;
    border-right: 0;
    border-bottom: 1px solid var(--color-line);
  }

  .conversation-detail__header {
    align-items: flex-start;
    flex-wrap: wrap;
  }

  .conversation-detail__actions {
    width: 100%;
    overflow-x: auto;
  }

  .customer-message {
    max-width: 92%;
  }
}
</style>
