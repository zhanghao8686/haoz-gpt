<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import {
  CircleAlert,
  Database,
  LoaderCircle,
  Plus,
  Search,
  X,
} from '@lucide/vue'
import { useRouter } from 'vue-router'
import { apiErrorMessage, apiRequest } from '../../api'
import type { KnowledgeBase } from './knowledgeContext'

interface ModelOption {
  id: number
  name: string
  capability: 'CHAT' | 'EMBEDDING' | 'RERANK'
  status: 'ENABLED' | 'DISABLED'
}

interface ProviderSummary {
  models: ModelOption[]
}

const router = useRouter()
const knowledgeBases = ref<KnowledgeBase[]>([])
const embeddingModels = ref<ModelOption[]>([])
const searchQuery = ref('')
const isLoading = ref(true)
const isCreating = ref(false)
const showCreateForm = ref(false)
const pageError = ref('')
const formError = ref('')
const form = reactive({
  name: '',
  description: '',
  embeddingModelConfigId: '' as number | '',
})

const filteredKnowledgeBases = computed(() => {
  const query = searchQuery.value.trim().toLocaleLowerCase()
  return query
    ? knowledgeBases.value.filter(knowledgeBase =>
      knowledgeBase.name.toLocaleLowerCase().includes(query)
      || knowledgeBase.description?.toLocaleLowerCase().includes(query))
    : knowledgeBases.value
})

/**
 * 查询知识库列表和可用 Embedding 模型。
 */
async function loadPage(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  try {
    const [knowledgeResponse, providers] = await Promise.all([
      apiRequest<KnowledgeBase[]>('/api/admin/v1/knowledge-bases'),
      apiRequest<ProviderSummary[]>('/api/admin/v1/model-providers'),
    ])
    knowledgeBases.value = knowledgeResponse.map(knowledgeBase => ({
      ...knowledgeBase,
      embeddingRebuildStatus: knowledgeBase.embeddingRebuildStatus ?? 'IDLE',
    }))
    embeddingModels.value = providers.flatMap(provider => provider.models)
      .filter(model => model.capability === 'EMBEDDING' && model.status === 'ENABLED')
    form.embeddingModelConfigId ||= embeddingModels.value[0]?.id ?? ''
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载知识库列表')
  } finally {
    isLoading.value = false
  }
}

/**
 * 打开知识库创建表单。
 */
function openCreateForm(): void {
  form.name = ''
  form.description = ''
  form.embeddingModelConfigId = embeddingModels.value[0]?.id ?? ''
  formError.value = ''
  showCreateForm.value = true
}

/**
 * 创建知识库并进入数据集页面。
 */
async function createKnowledgeBase(): Promise<void> {
  if (isCreating.value) {
    return
  }
  isCreating.value = true
  formError.value = ''
  try {
    const created = await apiRequest<KnowledgeBase>('/api/admin/v1/knowledge-bases', {
      method: 'POST',
      body: JSON.stringify({
        name: form.name.trim(),
        description: form.description.trim(),
        embeddingModelConfigId: Number(form.embeddingModelConfigId),
      }),
    })
    await router.push(`/knowledge/${created.id}/datasets`)
  } catch (error) {
    formError.value = apiErrorMessage(error, '创建知识库失败')
  } finally {
    isCreating.value = false
  }
}

/**
 * 返回模型主键对应的显示名称。
 *
 * @param modelConfigId 模型配置主键
 * @return 模型名称
 */
function modelName(modelConfigId: number): string {
  return embeddingModels.value.find(model => model.id === modelConfigId)?.name
    ?? `模型 ${modelConfigId}`
}

onMounted(loadPage)
</script>

<template>
  <section class="knowledge-list-page">
    <header class="knowledge-list-page__header">
      <div>
        <span>KNOWLEDGE BASES</span>
        <h1>知识库</h1>
        <p>导入资料、观察处理状态，并验证 RAG 检索结果。</p>
      </div>
      <button
        class="primary-button"
        type="button"
        data-testid="new-knowledge-button"
        @click="openCreateForm"
      >
        <Plus :size="16" />
        创建知识库
      </button>
    </header>

    <form
      v-if="showCreateForm"
      class="knowledge-create"
      data-testid="knowledge-create-form"
      @submit.prevent="createKnowledgeBase"
    >
      <div class="knowledge-create__heading">
        <div>
          <strong>创建知识库</strong>
          <span>绑定 Embedding 模型后即可上传文档。</span>
        </div>
        <button
          type="button"
          title="关闭创建表单"
          aria-label="关闭创建表单"
          @click="showCreateForm = false"
        >
          <X :size="16" />
        </button>
      </div>
      <div class="knowledge-create__fields">
        <label>
          <span>名称</span>
          <input v-model="form.name" name="knowledgeName" maxlength="100" required />
        </label>
        <label>
          <span>说明</span>
          <textarea
            v-model="form.description"
            name="knowledgeDescription"
            maxlength="500"
            rows="2"
            required
          />
        </label>
        <label>
          <span>Embedding 模型</span>
          <select
            v-model="form.embeddingModelConfigId"
            name="embeddingModelConfigId"
            required
          >
            <option disabled value="">请选择模型</option>
            <option v-for="model in embeddingModels" :key="model.id" :value="model.id">
              {{ model.name }}
            </option>
          </select>
        </label>
      </div>
      <p v-if="!embeddingModels.length" class="knowledge-create__hint">
        暂无可用 Embedding 模型，请先前往
        <RouterLink to="/account/models">账号 · 模型配置</RouterLink>。
      </p>
      <p v-if="formError" class="knowledge-list-page__error" role="alert">{{ formError }}</p>
      <div class="knowledge-create__actions">
        <button type="button" @click="showCreateForm = false">取消</button>
        <button
          class="primary-button"
          type="submit"
          :disabled="isCreating || !embeddingModels.length"
        >
          <LoaderCircle v-if="isCreating" class="spin" :size="15" />
          <Plus v-else :size="15" />
          {{ isCreating ? '创建中' : '创建并导入文档' }}
        </button>
      </div>
    </form>

    <div class="knowledge-list-page__toolbar">
      <label>
        <Search :size="15" />
        <input
          v-model="searchQuery"
          type="search"
          placeholder="搜索知识库"
          aria-label="搜索知识库"
        />
      </label>
      <span>{{ filteredKnowledgeBases.length }} 个知识库</span>
    </div>

    <div v-if="isLoading" class="knowledge-list-page__state" aria-live="polite">
      <LoaderCircle class="spin" :size="20" />
      正在加载知识库
    </div>

    <div v-else-if="!filteredKnowledgeBases.length" class="knowledge-list-page__state">
      <Database :size="25" />
      <strong>{{ searchQuery ? '没有匹配的知识库' : '还没有知识库' }}</strong>
      <button v-if="!searchQuery" type="button" @click="openCreateForm">
        创建第一个知识库
      </button>
    </div>

    <div v-else class="knowledge-list" aria-label="知识库列表">
      <RouterLink
        v-for="knowledgeBase in filteredKnowledgeBases"
        :key="knowledgeBase.id"
        :to="`/knowledge/${knowledgeBase.id}/${
          knowledgeBase.status === 'ARCHIVED' ? 'settings' : 'datasets'
        }`"
      >
        <span class="knowledge-list__icon"><Database :size="19" /></span>
        <div class="knowledge-list__body">
          <div>
            <h2>{{ knowledgeBase.name }}</h2>
            <span
              class="status"
              :class="{ 'status--archived': knowledgeBase.status === 'ARCHIVED' }"
            >
              {{ knowledgeBase.status === 'ARCHIVED' ? '已归档' : '可用' }}
            </span>
            <span
              v-if="knowledgeBase.embeddingRebuildStatus !== 'IDLE'"
              class="status"
              :class="{ 'status--failed': knowledgeBase.embeddingRebuildStatus === 'FAILED' }"
            >
              {{ knowledgeBase.embeddingRebuildStatus === 'FAILED' ? '重建失败' : '索引重建中' }}
            </span>
          </div>
          <p>{{ knowledgeBase.description || '尚未填写知识库说明' }}</p>
          <small>
            {{ modelName(knowledgeBase.embeddingModelConfigId) }}
            <template v-if="knowledgeBase.activeIndexVersion">
              · 索引 v{{ knowledgeBase.activeIndexVersion }}
            </template>
          </small>
        </div>
      </RouterLink>
    </div>

    <p v-if="pageError" class="knowledge-list-page__error" role="alert">
      <CircleAlert :size="15" />
      {{ pageError }}
    </p>
  </section>
</template>

<style scoped>
.knowledge-list-page {
  height: 100%;
  overflow: auto;
  padding: 30px 34px 48px;
  color: var(--color-ink);
}

.knowledge-list-page__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 28px;
  padding-bottom: 22px;
  border-bottom: 1px solid var(--color-line);
}

.knowledge-list-page__header span {
  color: var(--color-accent-strong);
  font-size: 9px;
  font-weight: 800;
}

.knowledge-list-page__header h1 {
  margin: 5px 0 0;
  font-size: 24px;
}

.knowledge-list-page__header p {
  margin: 7px 0 0;
  color: var(--color-muted);
  font-size: 11px;
}

.primary-button,
.knowledge-create__actions button,
.knowledge-list-page__state button {
  min-height: 35px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 0 12px;
  border: 1px solid var(--color-line);
  border-radius: 6px;
  background: #ffffff;
  color: #4f5b6d;
  font-size: 10px;
  font-weight: 750;
}

.primary-button {
  color: #ffffff;
  background: var(--color-accent-strong);
  border-color: var(--color-accent-strong);
}

.knowledge-create {
  margin: 18px 0;
  padding: 18px 0;
  border-bottom: 1px solid var(--color-line);
}

.knowledge-create__heading,
.knowledge-create__actions,
.knowledge-list-page__toolbar,
.knowledge-list__body > div {
  display: flex;
  align-items: center;
}

.knowledge-create__heading {
  justify-content: space-between;
  margin-bottom: 14px;
}

.knowledge-create__heading strong,
.knowledge-create__heading span {
  display: block;
}

.knowledge-create__heading strong {
  font-size: 13px;
}

.knowledge-create__heading span {
  margin-top: 3px;
  color: var(--color-muted);
  font-size: 10px;
}

.knowledge-create__heading button {
  width: 32px;
  height: 32px;
  display: grid;
  place-items: center;
  color: var(--color-muted);
  background: transparent;
  border: 0;
}

.knowledge-create__fields {
  display: grid;
  grid-template-columns: minmax(180px, 0.8fr) minmax(260px, 1.4fr) minmax(200px, 1fr);
  gap: 12px;
}

.knowledge-create__fields label {
  min-width: 0;
}

.knowledge-create__fields label > span {
  display: block;
  margin-bottom: 6px;
  color: #5e6979;
  font-size: 9px;
  font-weight: 750;
}

.knowledge-create__fields input,
.knowledge-create__fields textarea,
.knowledge-create__fields select {
  width: 100%;
  min-height: 36px;
  padding: 8px 10px;
  color: var(--color-ink);
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
  font: inherit;
  font-size: 10px;
  resize: vertical;
}

.knowledge-create__actions {
  justify-content: flex-end;
  gap: 8px;
  margin-top: 12px;
}

.knowledge-create__hint {
  margin: 9px 0 0;
  color: var(--color-muted);
  font-size: 10px;
}

.knowledge-create__hint a {
  color: var(--color-accent-strong);
}

.knowledge-list-page__toolbar {
  justify-content: space-between;
  gap: 12px;
  padding: 16px 0;
}

.knowledge-list-page__toolbar label {
  width: min(360px, 100%);
  min-height: 36px;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0 10px;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
  color: var(--color-subtle);
}

.knowledge-list-page__toolbar input {
  min-width: 0;
  flex: 1;
  border: 0;
  outline: 0;
  font-size: 10px;
}

.knowledge-list-page__toolbar > span {
  color: var(--color-muted);
  font-size: 10px;
}

.knowledge-list {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(280px, 1fr));
  gap: 10px;
}

.knowledge-list > a {
  min-width: 0;
  display: grid;
  grid-template-columns: 38px minmax(0, 1fr);
  gap: 10px;
  padding: 15px;
  color: inherit;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
  text-decoration: none;
}

.knowledge-list > a:hover {
  border-color: #aebfe8;
}

.knowledge-list__icon {
  width: 38px;
  height: 38px;
  display: grid;
  place-items: center;
  color: #17685f;
  background: #e3f4f0;
  border-radius: 6px;
}

.knowledge-list__body > div {
  min-width: 0;
  gap: 6px;
}

.knowledge-list__body h2 {
  min-width: 0;
  margin: 0;
  overflow: hidden;
  font-size: 12px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.knowledge-list__body p {
  min-height: 30px;
  margin: 7px 0;
  color: var(--color-muted);
  font-size: 10px;
  line-height: 1.5;
}

.knowledge-list__body small {
  color: var(--color-subtle);
  font-size: 9px;
}

.status {
  flex: 0 0 auto;
  padding: 3px 6px;
  color: #17685f;
  background: #e3f4f0;
  border-radius: 4px;
  font-size: 8px;
  font-weight: 750;
}

.status--archived {
  color: #667085;
  background: #eef0f3;
}

.status--failed {
  color: #b42318;
  background: #fff0ed;
}

.knowledge-list-page__state {
  min-height: 260px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: var(--color-muted);
  font-size: 10px;
}

.knowledge-list-page__state strong {
  color: var(--color-ink);
  font-size: 13px;
}

.knowledge-list-page__error {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 12px 0 0;
  color: var(--color-danger);
  font-size: 10px;
}

@media (max-width: 760px) {
  .knowledge-list-page {
    padding: 20px 14px 36px;
  }

  .knowledge-list-page__header {
    gap: 14px;
  }

  .knowledge-list-page__header p {
    display: none;
  }

  .knowledge-create__fields {
    grid-template-columns: 1fr;
  }

  .knowledge-list {
    grid-template-columns: 1fr;
  }
}
</style>
