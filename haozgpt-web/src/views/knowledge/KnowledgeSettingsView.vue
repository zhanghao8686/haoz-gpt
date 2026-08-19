<script setup lang="ts">
import { computed, inject, onMounted, reactive, ref, watch } from 'vue'
import { Archive, CircleAlert, LoaderCircle, Save } from '@lucide/vue'
import { useRouter } from 'vue-router'
import { apiErrorMessage, apiRequest } from '../../api'
import { knowledgeContextKey, type KnowledgeBase } from './knowledgeContext'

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
const knowledgeContext = inject(knowledgeContextKey)
const embeddingModels = ref<ModelOption[]>([])
const isLoadingModels = ref(true)
const isSaving = ref(false)
const isArchiving = ref(false)
const pageError = ref('')
const successMessage = ref('')
const form = reactive({
  name: '',
  description: '',
  embeddingModelConfigId: '' as number | '',
})

const isRebuilding = computed(() =>
  ['PENDING', 'RUNNING'].includes(
    knowledgeContext?.knowledge.value?.embeddingRebuildStatus ?? 'IDLE',
  ),
)

/**
 * 将知识库详情同步到编辑表单。
 *
 * @param knowledgeBase 当前知识库
 */
function fillForm(knowledgeBase?: KnowledgeBase): void {
  if (!knowledgeBase) {
    return
  }
  form.name = knowledgeBase.name
  form.description = knowledgeBase.description ?? ''
  form.embeddingModelConfigId = knowledgeBase.embeddingModelConfigId
}

/**
 * 查询可用 Embedding 模型。
 */
async function loadEmbeddingModels(): Promise<void> {
  isLoadingModels.value = true
  pageError.value = ''
  try {
    const providers = await apiRequest<ProviderSummary[]>('/api/admin/v1/model-providers')
    embeddingModels.value = providers.flatMap(provider => provider.models)
      .filter(model => model.capability === 'EMBEDDING' && model.status === 'ENABLED')
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载 Embedding 模型')
  } finally {
    isLoadingModels.value = false
  }
}

/**
 * 保存知识库名称、说明和 Embedding 模型。
 */
async function saveSettings(): Promise<void> {
  const knowledgeBase = knowledgeContext?.knowledge.value
  if (!knowledgeBase || isSaving.value) {
    return
  }
  isSaving.value = true
  pageError.value = ''
  successMessage.value = ''
  try {
    const updated = await apiRequest<KnowledgeBase>(
      `/api/admin/v1/knowledge-bases/${knowledgeBase.id}`,
      {
        method: 'PUT',
        body: JSON.stringify({
          name: form.name.trim(),
          description: form.description.trim(),
          status: knowledgeBase.status,
          embeddingModelConfigId: Number(form.embeddingModelConfigId),
        }),
      },
    )
    knowledgeContext?.replaceKnowledge(updated)
    successMessage.value = updated.embeddingRebuildStatus === 'PENDING'
      ? '设置已保存，新的 Embedding 索引正在后台重建。'
      : '知识库设置已保存。'
  } catch (error) {
    pageError.value = apiErrorMessage(error, '保存知识库设置失败')
  } finally {
    isSaving.value = false
  }
}

/**
 * 二次确认后归档当前知识库。
 */
async function archiveKnowledgeBase(): Promise<void> {
  const knowledgeBase = knowledgeContext?.knowledge.value
  if (!knowledgeBase || isArchiving.value || !confirm(
    `归档知识库“${knowledgeBase.name}”？归档后不能再被新 Agent 绑定，已有历史数据会保留。`,
  )) {
    return
  }
  isArchiving.value = true
  pageError.value = ''
  try {
    await apiRequest<KnowledgeBase>(`/api/admin/v1/knowledge-bases/${knowledgeBase.id}`, {
      method: 'PUT',
      body: JSON.stringify({
        name: knowledgeBase.name,
        description: knowledgeBase.description ?? '',
        status: 'ARCHIVED',
        embeddingModelConfigId: knowledgeBase.embeddingModelConfigId,
      }),
    })
    await router.push('/knowledge')
  } catch (error) {
    pageError.value = apiErrorMessage(error, '归档知识库失败')
  } finally {
    isArchiving.value = false
  }
}

watch(() => knowledgeContext?.knowledge.value, fillForm, { immediate: true })
onMounted(loadEmbeddingModels)
</script>

<template>
  <section class="knowledge-settings">
    <header>
      <span>SETTINGS</span>
      <h1>知识库设置</h1>
      <p>管理基础信息、Embedding 模型和归档状态。</p>
    </header>

    <form
      class="knowledge-settings__form"
      data-testid="knowledge-settings-form"
      @submit.prevent="saveSettings"
    >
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
          rows="4"
        />
      </label>
      <label>
        <span>Embedding 模型</span>
        <select
          v-model="form.embeddingModelConfigId"
          name="embeddingModelConfigId"
          required
          :disabled="isLoadingModels || isRebuilding"
        >
          <option
            v-if="!embeddingModels.some(model => model.id === form.embeddingModelConfigId)"
            :value="form.embeddingModelConfigId"
          >
            当前模型 {{ form.embeddingModelConfigId }}
          </option>
          <option v-for="model in embeddingModels" :key="model.id" :value="model.id">
            {{ model.name }}
          </option>
        </select>
        <small v-if="isRebuilding">索引重建完成前不能再次切换模型。</small>
        <small v-else>
          模型连接和能力配置请前往
          <RouterLink to="/account/models">账号 · 模型配置</RouterLink>。
        </small>
      </label>

      <div
        v-if="knowledgeContext?.knowledge.value?.embeddingRebuildStatus !== 'IDLE'"
        class="knowledge-settings__rebuild"
        :class="{
          'knowledge-settings__rebuild--failed':
            knowledgeContext?.knowledge.value?.embeddingRebuildStatus === 'FAILED',
        }"
        role="status"
      >
        <CircleAlert
          v-if="knowledgeContext?.knowledge.value?.embeddingRebuildStatus === 'FAILED'"
          :size="16"
        />
        <LoaderCircle v-else class="spin" :size="16" />
        <span>
          <strong>
            {{ knowledgeContext?.knowledge.value?.embeddingRebuildStatus === 'FAILED'
              ? '索引重建失败'
              : '索引重建中' }}
          </strong>
          <small>
            {{ knowledgeContext?.knowledge.value?.embeddingRebuildErrorSummary
              || '完成前继续使用当前活动索引版本。' }}
          </small>
        </span>
      </div>

      <p v-if="pageError" class="knowledge-settings__error" role="alert">{{ pageError }}</p>
      <p v-if="successMessage" class="knowledge-settings__success" role="status">
        {{ successMessage }}
      </p>

      <button
        type="submit"
        :disabled="isSaving || isLoadingModels || !form.embeddingModelConfigId"
      >
        <LoaderCircle v-if="isSaving" class="spin" :size="15" />
        <Save v-else :size="15" />
        {{ isSaving ? '保存中' : '保存设置' }}
      </button>
    </form>

    <section class="knowledge-settings__danger" aria-labelledby="knowledge-danger-heading">
      <div>
        <h2 id="knowledge-danger-heading">危险操作</h2>
        <p>归档后知识库不能再被新 Agent 绑定，已有运行和历史数据仍会保留。</p>
      </div>
      <button
        type="button"
        data-testid="archive-knowledge-button"
        :disabled="isArchiving || knowledgeContext?.knowledge.value?.status === 'ARCHIVED'"
        @click="archiveKnowledgeBase"
      >
        <LoaderCircle v-if="isArchiving" class="spin" :size="15" />
        <Archive v-else :size="15" />
        {{ knowledgeContext?.knowledge.value?.status === 'ARCHIVED' ? '已归档' : '归档知识库' }}
      </button>
    </section>
  </section>
</template>

<style scoped>
.knowledge-settings {
  height: 100%;
  overflow: auto;
  padding: 24px 28px 44px;
  color: var(--color-ink);
}

.knowledge-settings > header,
.knowledge-settings__form,
.knowledge-settings__danger {
  max-width: 820px;
  margin-right: auto;
  margin-left: auto;
}

.knowledge-settings > header > span {
  color: var(--color-accent-strong);
  font-size: 9px;
  font-weight: 800;
}

.knowledge-settings h1 {
  margin: 5px 0 0;
  font-size: 20px;
}

.knowledge-settings > header p {
  margin: 6px 0 0;
  color: var(--color-muted);
  font-size: 10px;
}

.knowledge-settings__form {
  display: grid;
  gap: 14px;
  padding: 22px 0;
}

.knowledge-settings__form label > span {
  display: block;
  margin-bottom: 6px;
  color: #5e6979;
  font-size: 9px;
  font-weight: 750;
}

.knowledge-settings__form input,
.knowledge-settings__form textarea,
.knowledge-settings__form select {
  width: 100%;
  min-height: 38px;
  padding: 8px 10px;
  color: var(--color-ink);
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
  font: inherit;
  font-size: 10px;
  resize: vertical;
}

.knowledge-settings__form label > small {
  display: block;
  margin-top: 5px;
  color: var(--color-muted);
  font-size: 9px;
}

.knowledge-settings__form a {
  color: var(--color-accent-strong);
}

.knowledge-settings__form > button,
.knowledge-settings__danger > button {
  min-height: 36px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  justify-self: start;
  padding: 0 12px;
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 1px solid var(--color-accent-strong);
  border-radius: 6px;
  font-size: 10px;
  font-weight: 750;
}

.knowledge-settings__rebuild {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 10px 12px;
  color: #17685f;
  background: #eaf7f4;
  border-left: 3px solid #35a58f;
}

.knowledge-settings__rebuild--failed {
  color: #b42318;
  background: #fff0ed;
  border-left-color: #d92d20;
}

.knowledge-settings__rebuild strong,
.knowledge-settings__rebuild small {
  display: block;
}

.knowledge-settings__rebuild strong {
  font-size: 10px;
}

.knowledge-settings__rebuild small {
  margin-top: 3px;
  font-size: 9px;
}

.knowledge-settings__error,
.knowledge-settings__success {
  margin: 0;
  font-size: 10px;
}

.knowledge-settings__error {
  color: var(--color-danger);
}

.knowledge-settings__success {
  color: #17685f;
}

.knowledge-settings__danger {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 18px;
  padding-top: 18px;
  border-top: 1px solid #f0c8c3;
}

.knowledge-settings__danger h2 {
  margin: 0;
  color: #9b251c;
  font-size: 13px;
}

.knowledge-settings__danger p {
  margin: 5px 0 0;
  color: var(--color-muted);
  font-size: 9px;
}

.knowledge-settings__danger > button {
  flex: 0 0 auto;
  color: #b42318;
  background: #ffffff;
  border-color: #e5aaa3;
}

@media (max-width: 760px) {
  .knowledge-settings {
    padding: 18px 14px 36px;
  }

  .knowledge-settings__danger {
    align-items: stretch;
    flex-direction: column;
  }

  .knowledge-settings__danger > button {
    align-self: flex-start;
  }
}
</style>
