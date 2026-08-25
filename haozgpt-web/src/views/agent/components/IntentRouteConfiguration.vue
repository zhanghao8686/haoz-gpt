<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { LoaderCircle, Plus, Save, Trash2 } from '@lucide/vue'
import { apiErrorMessage, apiRequest } from '../../../api'

interface IntentRoute {
  id: number
  intentCode: string
  name: string
  description?: string
  recognitionMode: 'RULE' | 'MODEL' | 'HYBRID'
  recognitionConfig: {
    schemaVersion?: number
    keywords?: string[]
    matchMode?: string
  }
  targetType: string
  targetConfig: unknown
  priority: number
  enabled: boolean
  defaultRoute: boolean
}

const props = defineProps<{
  agentId: number
}>()

const routes = ref<IntentRoute[]>([])
const editingId = ref<number>()
const isLoading = ref(true)
const isSaving = ref(false)
const errorMessage = ref('')
const successMessage = ref('')

const form = reactive({
  intentCode: '',
  name: '',
  description: '',
  recognitionMode: 'RULE' as IntentRoute['recognitionMode'],
  keywords: '',
  matchMode: 'ANY',
  targetType: 'KNOWLEDGE_QA',
  targetConfig: '{}',
  priority: 0,
  enabled: true,
  defaultRoute: false,
})

/**
 * 加载当前 Agent 的意图路由。
 */
async function loadRoutes(): Promise<void> {
  isLoading.value = true
  errorMessage.value = ''
  try {
    routes.value = await apiRequest<IntentRoute[]>(
      `/api/admin/v1/agents/${props.agentId}/intent-routes`,
    )
  } catch (error) {
    errorMessage.value = apiErrorMessage(error, '无法加载意图路由')
  } finally {
    isLoading.value = false
  }
}

/**
 * 清空意图路由编辑区。
 */
function resetForm(): void {
  editingId.value = undefined
  Object.assign(form, {
    intentCode: '',
    name: '',
    description: '',
    recognitionMode: 'RULE',
    keywords: '',
    matchMode: 'ANY',
    targetType: 'KNOWLEDGE_QA',
    targetConfig: '{}',
    priority: 0,
    enabled: true,
    defaultRoute: false,
  })
  errorMessage.value = ''
  successMessage.value = ''
}

/**
 * 将已有路由载入编辑区。
 *
 * @param route 意图路由
 */
function editRoute(route: IntentRoute): void {
  editingId.value = route.id
  Object.assign(form, {
    intentCode: route.intentCode,
    name: route.name,
    description: route.description ?? '',
    recognitionMode: route.recognitionMode,
    keywords: (route.recognitionConfig.keywords ?? []).join(', '),
    matchMode: route.recognitionConfig.matchMode ?? 'ANY',
    targetType: route.targetType,
    targetConfig: JSON.stringify(route.targetConfig ?? {}, null, 2),
    priority: route.priority,
    enabled: route.enabled,
    defaultRoute: route.defaultRoute,
  })
  errorMessage.value = ''
  successMessage.value = ''
}

/**
 * 保存当前意图路由。
 */
async function saveRoute(): Promise<void> {
  errorMessage.value = ''
  successMessage.value = ''
  isSaving.value = true
  try {
    const targetConfig = JSON.parse(form.targetConfig || '{}') as unknown
    if (!targetConfig || typeof targetConfig !== 'object' || Array.isArray(targetConfig)) {
      throw new Error('目标配置必须是 JSON 对象')
    }
    const keywords = form.keywords
      .split(',')
      .map(keyword => keyword.trim())
      .filter(Boolean)
    const routeId = editingId.value
    const saved = await apiRequest<IntentRoute>(
      routeId === undefined
        ? `/api/admin/v1/agents/${props.agentId}/intent-routes`
        : `/api/admin/v1/agents/${props.agentId}/intent-routes/${routeId}`,
      {
        method: routeId === undefined ? 'POST' : 'PUT',
        body: JSON.stringify({
          intentCode: form.intentCode.trim(),
          name: form.name.trim(),
          description: form.description.trim(),
          recognitionMode: form.recognitionMode,
          recognitionConfig: {
            schemaVersion: 1,
            ...(!form.defaultRoute && form.recognitionMode !== 'MODEL'
              ? { keywords, matchMode: form.matchMode }
              : {}),
          },
          targetType: form.targetType,
          targetConfig,
          priority: form.priority,
          enabled: form.enabled,
          defaultRoute: form.defaultRoute,
        }),
      },
    )
    const index = routes.value.findIndex(route => route.id === saved.id)
    if (index >= 0) {
      routes.value[index] = saved
    } else {
      routes.value.push(saved)
    }
    routes.value.sort((left, right) => right.priority - left.priority)
    resetForm()
    successMessage.value = routeId === undefined ? '意图路由已创建' : '意图路由已保存'
  } catch (error) {
    errorMessage.value = error instanceof SyntaxError
      ? '目标配置不是有效 JSON'
      : error instanceof Error
        ? error.message
        : apiErrorMessage(error, '保存意图路由失败')
  } finally {
    isSaving.value = false
  }
}

/**
 * 删除指定意图路由。
 *
 * @param route 意图路由
 */
async function deleteRoute(route: IntentRoute): Promise<void> {
  if (!confirm(`删除意图路由“${route.name}”？`)) {
    return
  }
  errorMessage.value = ''
  try {
    await apiRequest<void>(
      `/api/admin/v1/agents/${props.agentId}/intent-routes/${route.id}`,
      { method: 'DELETE' },
    )
    routes.value = routes.value.filter(item => item.id !== route.id)
    if (editingId.value === route.id) {
      resetForm()
    }
  } catch (error) {
    errorMessage.value = apiErrorMessage(error, '删除意图路由失败')
  }
}

onMounted(loadRoutes)
</script>

<template>
  <div class="intent-routes" data-testid="intent-route-configuration">
    <div v-if="isLoading" class="intent-routes__state">
      <LoaderCircle class="spin" :size="15" />
      正在加载意图路由
    </div>
    <template v-else>
      <div v-if="routes.length" class="intent-routes__list">
        <article v-for="route in routes" :key="route.id">
          <button type="button" class="intent-routes__summary" @click="editRoute(route)">
            <strong>{{ route.name }}</strong>
            <span>{{ route.intentCode }} · {{ route.targetType }} · 优先级 {{ route.priority }}</span>
          </button>
          <button
            type="button"
            title="删除意图路由"
            aria-label="删除意图路由"
            @click="deleteRoute(route)"
          >
            <Trash2 :size="13" />
          </button>
        </article>
      </div>
      <p v-else class="intent-routes__empty">还没有意图路由，未命中时走普通对话。</p>

      <div class="intent-routes__editor">
        <div class="intent-routes__editor-heading">
          <strong>{{ editingId === undefined ? '新增路由' : '编辑路由' }}</strong>
          <button v-if="editingId !== undefined" type="button" @click="resetForm">
            <Plus :size="13" />
            新增
          </button>
        </div>
        <div class="intent-routes__grid">
          <label>
            <span>意图编码</span>
            <input v-model="form.intentCode" name="intentCode" maxlength="64" />
          </label>
          <label>
            <span>名称</span>
            <input v-model="form.name" name="intentName" maxlength="100" />
          </label>
          <label>
            <span>识别方式</span>
            <select v-model="form.recognitionMode" name="intentRecognitionMode">
              <option value="RULE">规则</option>
              <option value="MODEL">模型</option>
              <option value="HYBRID">规则优先混合</option>
            </select>
          </label>
          <label>
            <span>目标类型</span>
            <select v-model="form.targetType" name="intentTargetType">
              <option value="KNOWLEDGE_QA">知识库问答</option>
              <option value="SMALL_TALK">闲聊</option>
              <option value="BUSINESS_CONSULT">业务咨询</option>
              <option value="HUMAN_SERVICE">人工客服</option>
              <option value="REFUSAL">拒答</option>
              <option value="SAFETY_SENSITIVE">安全敏感</option>
              <option value="PROCESS_HANDLING">流程办理</option>
            </select>
          </label>
          <label v-if="!form.defaultRoute && form.recognitionMode !== 'MODEL'" class="wide">
            <span>关键词，使用英文逗号分隔</span>
            <input v-model="form.keywords" name="intentKeywords" />
          </label>
          <label>
            <span>优先级</span>
            <input v-model.number="form.priority" name="intentPriority" type="number" />
          </label>
          <label class="intent-routes__toggle">
            <input v-model="form.enabled" type="checkbox" />
            <span>启用</span>
          </label>
          <label class="intent-routes__toggle">
            <input v-model="form.defaultRoute" type="checkbox" />
            <span>默认路由</span>
          </label>
          <label class="wide">
            <span>目标配置 JSON</span>
            <textarea v-model="form.targetConfig" name="intentTargetConfig" rows="3" />
          </label>
        </div>
        <button
          type="button"
          class="intent-routes__save"
          data-testid="save-intent-route"
          :disabled="isSaving || !form.intentCode.trim() || !form.name.trim()"
          @click="saveRoute"
        >
          <LoaderCircle v-if="isSaving" class="spin" :size="14" />
          <Save v-else :size="14" />
          {{ isSaving ? '保存中' : '保存路由' }}
        </button>
      </div>
    </template>
    <p v-if="errorMessage" class="intent-routes__error" role="alert">{{ errorMessage }}</p>
    <p v-else-if="successMessage" class="intent-routes__success" role="status">
      {{ successMessage }}
    </p>
  </div>
</template>

<style scoped>
.intent-routes,
.intent-routes__list {
  display: grid;
  gap: 8px;
}

.intent-routes__state,
.intent-routes__empty {
  color: var(--color-muted);
  font-size: 9px;
}

.intent-routes__state {
  display: flex;
  align-items: center;
  gap: 6px;
}

.intent-routes__list article {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 30px;
  gap: 6px;
}

.intent-routes__summary,
.intent-routes__list article > button:last-child,
.intent-routes__editor-heading button {
  color: #536074;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 5px;
}

.intent-routes__summary {
  min-width: 0;
  padding: 8px 9px;
  text-align: left;
}

.intent-routes__summary strong,
.intent-routes__summary span {
  display: block;
}

.intent-routes__summary strong {
  color: #344054;
  font-size: 9px;
}

.intent-routes__summary span {
  margin-top: 3px;
  font-size: 8px;
}

.intent-routes__list article > button:last-child {
  display: grid;
  place-items: center;
  color: #98463f;
}

.intent-routes__editor {
  margin-top: 4px;
  padding: 10px;
  background: #f7f9fc;
  border: 1px solid #e2e7ee;
  border-radius: 6px;
}

.intent-routes__editor-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 9px;
}

.intent-routes__editor-heading strong {
  color: #3f4b5d;
  font-size: 9px;
}

.intent-routes__editor-heading button {
  min-height: 26px;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 0 7px;
  font-size: 8px;
}

.intent-routes__grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}

.intent-routes__grid label {
  min-width: 0;
  display: grid;
  gap: 5px;
}

.intent-routes__grid .wide {
  grid-column: 1 / -1;
}

.intent-routes__grid span {
  color: #667085;
  font-size: 8px;
  font-weight: 700;
}

.intent-routes__grid input,
.intent-routes__grid select,
.intent-routes__grid textarea {
  width: 100%;
  min-width: 0;
  padding: 7px 8px;
  color: #273142;
  background: #ffffff;
  border: 1px solid #d8dfe9;
  border-radius: 5px;
  font-size: 9px;
}

.intent-routes__grid .intent-routes__toggle {
  display: flex;
  align-items: center;
  gap: 6px;
}

.intent-routes__grid .intent-routes__toggle input {
  width: auto;
}

.intent-routes__save {
  min-height: 30px;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  margin-top: 9px;
  padding: 0 9px;
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 1px solid var(--color-accent-strong);
  border-radius: 5px;
  font-size: 8px;
  font-weight: 700;
}

.intent-routes__error,
.intent-routes__success {
  margin: 0;
  font-size: 8px;
}

.intent-routes__error {
  color: #963b35;
}

.intent-routes__success {
  color: #17685f;
}

@media (max-width: 560px) {
  .intent-routes__grid {
    grid-template-columns: 1fr;
  }

  .intent-routes__grid .wide {
    grid-column: auto;
  }
}
</style>
