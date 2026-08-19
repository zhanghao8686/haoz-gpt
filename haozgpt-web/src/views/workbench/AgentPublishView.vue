<script setup lang="ts">
import { computed, inject, onMounted, ref } from 'vue'
import {
  ExternalLink,
  KeyRound,
  LoaderCircle,
  Rocket,
  ShieldCheck,
  Trash2,
} from '@lucide/vue'
import { ApiError, apiErrorMessage, apiRequest } from '../../api'
import { agentContextKey } from './agentContext'

interface PublicationView {
  id: number
  agentId: number
  name: string
  versionNo: number
  draftWorkflowVersion: number
  status: string
  publishedAt: string
}

interface ApiTokenView {
  id: number
  agentId: number
  name: string
  prefix: string
  status: string
  createdAt: string
}

interface CreatedApiTokenView extends ApiTokenView {
  token: string
}

const agentContext = inject(agentContextKey)
const publication = ref<PublicationView>()
const apiTokens = ref<ApiTokenView[]>([])
const apiTokenName = ref('')
const oneTimeToken = ref('')
const isLoading = ref(true)
const isPublishing = ref(false)
const isOffline = ref(false)
const isCreatingToken = ref(false)
const revokingTokenId = ref<number>()
const pageError = ref('')

const publicChatPath = computed(() =>
  agentContext?.agent.value ? `/chat/${agentContext.agent.value.id}` : '',
)

/**
 * 查询当前线上版本和有效 API Token。
 */
async function loadPublication(): Promise<void> {
  const agent = agentContext?.agent.value
  if (!agent) {
    isLoading.value = false
    return
  }
  isLoading.value = true
  pageError.value = ''
  try {
    publication.value = await apiRequest<PublicationView>(
      `/api/admin/v1/agents/${agent.id}/publication`,
    )
    apiTokens.value = await apiRequest<ApiTokenView[]>(
      `/api/admin/v1/agents/${agent.id}/api-tokens`,
    )
  } catch (error) {
    if (error instanceof ApiError && error.status === 404) {
      publication.value = undefined
      apiTokens.value = []
    } else {
      pageError.value = apiErrorMessage(error, '无法加载发布状态')
    }
  } finally {
    isLoading.value = false
  }
}

/**
 * 将当前已保存草稿发布成新的不可变版本。
 */
async function publishAgent(): Promise<void> {
  const agent = agentContext?.agent.value
  if (!agent || isPublishing.value) {
    return
  }
  isPublishing.value = true
  pageError.value = ''
  oneTimeToken.value = ''
  try {
    publication.value = await apiRequest<PublicationView>(
      `/api/admin/v1/agents/${agent.id}/publications`,
      { method: 'POST' },
    )
    apiTokens.value = await apiRequest<ApiTokenView[]>(
      `/api/admin/v1/agents/${agent.id}/api-tokens`,
    )
  } catch (error) {
    pageError.value = apiErrorMessage(error, '发布 Agent 失败')
  } finally {
    isPublishing.value = false
  }
}

/**
 * 明确确认后下线当前发布版本。
 */
async function offlineAgent(): Promise<void> {
  const agent = agentContext?.agent.value
  if (!agent || !publication.value || isOffline.value || !confirm(
    `下线 Agent“${agent.name}”？门户、公开聊天和开放 API 将停止使用当前版本。`,
  )) {
    return
  }
  isOffline.value = true
  pageError.value = ''
  oneTimeToken.value = ''
  try {
    await apiRequest<void>(`/api/admin/v1/agents/${agent.id}/offline`, {
      method: 'POST',
    })
    publication.value = undefined
    apiTokens.value = []
  } catch (error) {
    pageError.value = apiErrorMessage(error, '下线 Agent 失败')
  } finally {
    isOffline.value = false
  }
}

/**
 * 创建一个只展示一次明文的开放 API Token。
 */
async function createApiToken(): Promise<void> {
  const agent = agentContext?.agent.value
  const name = apiTokenName.value.trim()
  if (!agent || !publication.value || !name || isCreatingToken.value) {
    return
  }
  isCreatingToken.value = true
  pageError.value = ''
  oneTimeToken.value = ''
  try {
    const created = await apiRequest<CreatedApiTokenView>(
      `/api/admin/v1/agents/${agent.id}/api-tokens`,
      {
        method: 'POST',
        body: JSON.stringify({ name }),
      },
    )
    const { token, ...tokenView } = created
    apiTokens.value.unshift(tokenView)
    oneTimeToken.value = token
    apiTokenName.value = ''
  } catch (error) {
    pageError.value = apiErrorMessage(error, '创建 API Token 失败')
  } finally {
    isCreatingToken.value = false
  }
}

/**
 * 明确确认后撤销指定开放 API Token。
 *
 * @param token Token 摘要
 */
async function revokeApiToken(token: ApiTokenView): Promise<void> {
  const agent = agentContext?.agent.value
  if (
    !agent
    || revokingTokenId.value !== undefined
    || !confirm(`撤销 API Token“${token.name}”？撤销后无法恢复。`)
  ) {
    return
  }
  revokingTokenId.value = token.id
  pageError.value = ''
  oneTimeToken.value = ''
  try {
    await apiRequest<void>(
      `/api/admin/v1/agents/${agent.id}/api-tokens/${token.id}`,
      { method: 'DELETE' },
    )
    apiTokens.value = apiTokens.value.filter(item => item.id !== token.id)
  } catch (error) {
    pageError.value = apiErrorMessage(error, '撤销 API Token 失败')
  } finally {
    revokingTokenId.value = undefined
  }
}

/**
 * 将 ISO 时间转换为本地展示文本。
 *
 * @param value ISO 时间
 * @return 本地时间
 */
function formatDateTime(value: string): string {
  return new Intl.DateTimeFormat('zh-CN', {
    dateStyle: 'medium',
    timeStyle: 'short',
  }).format(new Date(value))
}

onMounted(loadPublication)
</script>

<template>
  <section class="agent-publish">
    <header>
      <div>
        <span>RELEASE</span>
        <h1>发布管理</h1>
        <p>草稿只有显式发布后才会影响门户、公开聊天和开放 API。</p>
      </div>
    </header>

    <div v-if="isLoading" class="agent-publish__state" aria-live="polite">
      <LoaderCircle class="spin" :size="20" />
      正在加载发布状态
    </div>

    <template v-else>
      <section class="publication-status">
        <div>
          <span class="publication-status__icon"><ShieldCheck :size="20" /></span>
          <div>
            <strong v-if="publication">线上版本 v{{ publication.versionNo }}</strong>
            <strong v-else>当前没有线上版本</strong>
            <small v-if="publication">
              来源草稿 v{{ publication.draftWorkflowVersion }} ·
              {{ formatDateTime(publication.publishedAt) }}
            </small>
            <small v-else>发布后生成不可变快照，后续草稿修改不会自动影响线上版本。</small>
          </div>
        </div>
        <div class="publication-status__actions">
          <button
            v-if="publication"
            type="button"
            data-testid="offline-agent"
            :disabled="isOffline"
            @click="offlineAgent"
          >
            {{ isOffline ? '下线中' : '下线' }}
          </button>
          <button type="button" class="primary" :disabled="isPublishing" @click="publishAgent">
            <LoaderCircle v-if="isPublishing" class="spin" :size="15" />
            <Rocket v-else :size="15" />
            {{ publication ? '发布新版本' : '发布当前草稿' }}
          </button>
        </div>
      </section>

      <section v-if="publication" class="publication-section">
        <header>
          <div>
            <span>正式入口</span>
            <strong>{{ publicChatPath }}</strong>
          </div>
          <a
            :href="publicChatPath"
            target="_blank"
            rel="noreferrer"
            title="打开公开聊天"
            aria-label="打开公开聊天"
          >
            <ExternalLink :size="16" />
          </a>
        </header>
      </section>

      <section v-if="publication" class="publication-section">
        <header>
          <div>
            <span>开放 API Token</span>
            <strong>{{ apiTokens.length }} 个有效 Token</strong>
          </div>
          <KeyRound :size="18" />
        </header>

        <form data-testid="api-token-form" @submit.prevent="createApiToken">
          <input
            v-model="apiTokenName"
            name="apiTokenName"
            maxlength="100"
            required
            placeholder="Token 名称"
            aria-label="Token 名称"
          />
          <button type="submit" :disabled="!apiTokenName.trim() || isCreatingToken">
            {{ isCreatingToken ? '创建中' : '创建 Token' }}
          </button>
        </form>

        <div v-if="oneTimeToken" class="one-time-token" role="status">
          <strong>请立即保存，关闭页面后不再显示</strong>
          <code>{{ oneTimeToken }}</code>
        </div>

        <div v-if="apiTokens.length" class="api-token-list">
          <article v-for="token in apiTokens" :key="token.id">
            <div>
              <strong>{{ token.name }}</strong>
              <span>{{ token.prefix }}… · {{ formatDateTime(token.createdAt) }}</span>
            </div>
            <button
              type="button"
              :title="`撤销 ${token.name}`"
              :aria-label="`撤销 ${token.name}`"
              :disabled="revokingTokenId !== undefined"
              @click="revokeApiToken(token)"
            >
              <LoaderCircle v-if="revokingTokenId === token.id" class="spin" :size="15" />
              <Trash2 v-else :size="15" />
            </button>
          </article>
        </div>
        <p v-else class="publication-section__empty">还没有开放 API Token</p>
      </section>

      <p v-if="pageError" class="agent-publish__error" role="alert">{{ pageError }}</p>
    </template>
  </section>
</template>

<style scoped>
.agent-publish {
  height: 100%;
  overflow: auto;
  padding: 28px 32px 48px;
}

.agent-publish > header {
  max-width: 900px;
  margin: 0 auto;
  padding-bottom: 18px;
  border-bottom: 1px solid var(--color-line);
}

.agent-publish > header span,
.publication-section header span {
  color: var(--color-accent-strong);
  font-size: 9px;
  font-weight: 800;
}

.agent-publish h1 {
  margin: 5px 0 0;
  font-size: 22px;
}

.agent-publish > header p {
  margin: 7px 0 0;
  color: var(--color-muted);
  font-size: 11px;
}

.publication-status,
.publication-section {
  max-width: 900px;
  margin: 0 auto;
  padding: 20px 0;
  border-bottom: 1px solid var(--color-line);
}

.publication-status,
.publication-status > div,
.publication-status__actions,
.publication-section header,
.api-token-list article {
  display: flex;
  align-items: center;
}

.publication-status {
  justify-content: space-between;
  gap: 20px;
}

.publication-status > div {
  min-width: 0;
  gap: 11px;
}

.publication-status__icon {
  width: 40px;
  height: 40px;
  flex: 0 0 auto;
  display: grid;
  place-items: center;
  color: #17685f;
  background: #e3f4f0;
  border-radius: 7px;
}

.publication-status strong,
.publication-status small,
.publication-section header strong {
  display: block;
}

.publication-status strong {
  font-size: 13px;
}

.publication-status small {
  margin-top: 4px;
  color: var(--color-muted);
  font-size: 9px;
}

.publication-status__actions {
  gap: 7px;
}

.publication-status button,
.publication-section form button {
  min-height: 34px;
  padding: 0 11px;
  color: #586477;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
  font-size: 10px;
  font-weight: 700;
}

.publication-status button.primary {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: #ffffff;
  background: var(--color-accent-strong);
  border-color: var(--color-accent-strong);
}

.publication-section header {
  justify-content: space-between;
  gap: 12px;
}

.publication-section header strong {
  margin-top: 4px;
  color: var(--color-ink);
  font-size: 11px;
}

.publication-section header a,
.api-token-list button {
  width: 32px;
  height: 32px;
  display: grid;
  place-items: center;
  color: #5d697b;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}

.publication-section form {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: 8px;
  margin-top: 14px;
}

.publication-section form input {
  min-width: 0;
  padding: 9px 10px;
  border: 1px solid #d8dfe9;
  border-radius: 6px;
  font-size: 11px;
}

.api-token-list {
  display: grid;
  gap: 7px;
  margin-top: 13px;
}

.api-token-list article {
  justify-content: space-between;
  gap: 12px;
  padding: 10px 11px;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}

.api-token-list strong,
.api-token-list span {
  display: block;
}

.api-token-list strong {
  font-size: 10px;
}

.api-token-list span {
  margin-top: 3px;
  color: var(--color-muted);
  font-size: 9px;
}

.api-token-list button {
  color: var(--color-danger);
}

.one-time-token {
  margin-top: 12px;
  padding: 10px;
  color: #7b5719;
  background: #fff8e9;
  border: 1px solid #ead7a6;
  border-radius: 6px;
  font-size: 10px;
}

.one-time-token strong,
.one-time-token code {
  display: block;
}

.one-time-token code {
  margin-top: 6px;
  overflow-wrap: anywhere;
}

.publication-section__empty,
.agent-publish__error {
  color: var(--color-muted);
  font-size: 10px;
}

.agent-publish__error {
  max-width: 900px;
  margin: 14px auto 0;
  color: var(--color-danger);
}

.agent-publish__state {
  min-height: 280px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: var(--color-muted);
  font-size: 11px;
}

@media (max-width: 720px) {
  .agent-publish {
    padding: 22px 16px 40px;
  }

  .publication-status {
    align-items: flex-start;
    flex-direction: column;
  }
}
</style>
