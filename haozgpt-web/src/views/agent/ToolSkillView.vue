<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import {
  Braces,
  CheckCircle2,
  CircleAlert,
  FlaskConical,
  KeyRound,
  LoaderCircle,
  Plus,
  RotateCcw,
  Wrench,
} from '@lucide/vue'
import { ApiError, apiErrorMessage, apiRequest } from '../../api'

type ConfigStatus = 'ENABLED' | 'DISABLED'
type ToolMethod = 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE'

interface ToolSummary {
  id: string | number
  name: string
  description?: string
  method: ToolMethod
  urlTemplate: string
  allowedHosts: string[]
  requestHeaders?: Record<string, string>
  parameterSchema?: unknown
  requestBodyTemplate?: unknown
  responseJsonPointer?: string
  connectTimeoutMs?: number
  readTimeoutMs?: number
  maxResponseBytes?: number
  maxOutputBytes?: number
  credentialHeader?: string
  credentialConfigured: boolean
  status: ConfigStatus
}

interface SkillSummary {
  id: string | number
  name: string
  description?: string
  prompt?: string
  knowledgeBaseIds?: Array<string | number>
  toolIds?: Array<string | number>
  status: ConfigStatus
  validationResult?: string
}

interface ToolTestResult {
  statusCode: number
  output: unknown
}

const props = defineProps<{
  resource: 'tools' | 'skills'
}>()

const DEFAULT_MANIFEST = {
  schemaVersion: 1,
  name: '',
  description: '',
  prompt: '',
  knowledgeBaseIds: [],
  toolIds: [],
}

const tools = ref<ToolSummary[]>([])
const skills = ref<SkillSummary[]>([])
const editingToolId = ref<string | number>()
const editingSkillId = ref<string | number>()
const isLoading = ref(true)
const isSaving = ref(false)
const testingToolId = ref<string | number>()
const pageError = ref('')
const formError = ref('')
const successMessage = ref('')
const toolTestMessage = ref('')

const toolForm = reactive({
  name: '',
  description: '',
  method: 'GET' as ToolMethod,
  urlTemplate: '',
  allowedHosts: '',
  requestHeaders: '{}',
  requestBodyTemplate: '{}',
  responseJsonPointer: '',
  connectTimeoutMs: 5000,
  readTimeoutMs: 30000,
  maxResponseBytes: 1048576,
  maxOutputBytes: 262144,
  credentialHeader: 'Authorization',
  credential: '',
  status: 'ENABLED' as ConfigStatus,
})

const skillForm = reactive({
  manifest: JSON.stringify(DEFAULT_MANIFEST, null, 2),
  status: 'ENABLED' as ConfigStatus,
})

const toolSubmitLabel = computed(() =>
  editingToolId.value === undefined ? '创建工具' : '保存工具',
)

const skillSubmitLabel = computed(() =>
  editingSkillId.value === undefined ? '导入技能' : '保存技能',
)

/**
 * 将未知错误转成界面可读信息。
 *
 * @param error 捕获到的错误
 * @return 错误说明
 */
function errorDetail(error: unknown): string {
  return apiErrorMessage(error, '请求失败，请稍后重试')
}

/**
 * 补齐工具接口可能省略的默认字段。
 *
 * @param tool 工具响应
 * @return 可直接编辑的工具
 */
function normalizeTool(tool: ToolSummary): ToolSummary {
  return {
    ...tool,
    allowedHosts: tool.allowedHosts ?? [],
    requestHeaders: tool.requestHeaders ?? {},
    parameterSchema: tool.parameterSchema ?? {},
    requestBodyTemplate: tool.requestBodyTemplate ?? {},
    connectTimeoutMs: tool.connectTimeoutMs ?? 5000,
    readTimeoutMs: tool.readTimeoutMs ?? 30000,
    maxResponseBytes: tool.maxResponseBytes ?? 1048576,
    maxOutputBytes: tool.maxOutputBytes ?? 262144,
    credentialConfigured: Boolean(tool.credentialConfigured),
    status: tool.status ?? 'ENABLED',
  }
}

/**
 * 只加载当前稳定路由对应的能力资源。
 */
async function loadPage(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  try {
    if (props.resource === 'tools') {
      const response = await apiRequest<ToolSummary[]>('/api/admin/v1/tools')
      tools.value = response.map(normalizeTool)
    } else {
      skills.value = await apiRequest<SkillSummary[]>('/api/admin/v1/skills')
    }
  } catch (error) {
    pageError.value = errorDetail(error)
  } finally {
    isLoading.value = false
  }
}

/**
 * 清空当前操作提示。
 */
function clearMessages(): void {
  formError.value = ''
  successMessage.value = ''
  toolTestMessage.value = ''
}

/**
 * 清空工具编辑表单。
 */
function resetToolForm(): void {
  editingToolId.value = undefined
  Object.assign(toolForm, {
    name: '',
    description: '',
    method: 'GET',
    urlTemplate: '',
    allowedHosts: '',
    requestHeaders: '{}',
    requestBodyTemplate: '{}',
    responseJsonPointer: '',
    connectTimeoutMs: 5000,
    readTimeoutMs: 30000,
    maxResponseBytes: 1048576,
    maxOutputBytes: 262144,
    credentialHeader: 'Authorization',
    credential: '',
    status: 'ENABLED',
  })
  clearMessages()
}

/**
 * 将工具数据放入编辑表单，服务端凭证始终留空。
 *
 * @param tool 工具摘要
 */
function editTool(tool: ToolSummary): void {
  editingToolId.value = tool.id
  Object.assign(toolForm, {
    name: tool.name,
    description: tool.description ?? '',
    method: tool.method,
    urlTemplate: tool.urlTemplate,
    allowedHosts: tool.allowedHosts.join(', '),
    requestHeaders: JSON.stringify(tool.requestHeaders ?? {}, null, 2),
    requestBodyTemplate: JSON.stringify(tool.requestBodyTemplate ?? {}, null, 2),
    responseJsonPointer: tool.responseJsonPointer ?? '',
    connectTimeoutMs: tool.connectTimeoutMs ?? 5000,
    readTimeoutMs: tool.readTimeoutMs ?? 30000,
    maxResponseBytes: tool.maxResponseBytes ?? 1048576,
    maxOutputBytes: tool.maxOutputBytes ?? 262144,
    credentialHeader: tool.credentialHeader ?? 'Authorization',
    credential: '',
    status: tool.status,
  })
  clearMessages()
}

/**
 * 解析表单中的 JSON 对象。
 *
 * @param value JSON 文本
 * @param fieldName 字段名称
 * @return JSON 对象
 */
function parseJsonObject(value: string, fieldName: string): Record<string, unknown> {
  try {
    const parsed = JSON.parse(value || '{}') as unknown
    if (!parsed || Array.isArray(parsed) || typeof parsed !== 'object') {
      throw new Error()
    }
    return parsed as Record<string, unknown>
  } catch {
    throw new Error(`${fieldName}必须是 JSON 对象`)
  }
}

/**
 * 创建或更新 HTTP 工具。
 */
async function saveTool(): Promise<void> {
  clearMessages()
  isSaving.value = true
  try {
    const requestHeaders = parseJsonObject(toolForm.requestHeaders, '请求头')
    const requestBodyTemplate = parseJsonObject(toolForm.requestBodyTemplate, '请求体模板')
    const toolId = editingToolId.value
    const saved = normalizeTool(await apiRequest<ToolSummary>(
      toolId === undefined ? '/api/admin/v1/tools' : `/api/admin/v1/tools/${toolId}`,
      {
        method: toolId === undefined ? 'POST' : 'PUT',
        body: JSON.stringify({
          name: toolForm.name.trim(),
          description: toolForm.description.trim(),
          method: toolForm.method,
          urlTemplate: toolForm.urlTemplate.trim(),
          allowedHosts: toolForm.allowedHosts
            .split(',')
            .map((host) => host.trim())
            .filter(Boolean),
          requestHeaders,
          parameterSchema: {},
          requestBodyTemplate,
          responseJsonPointer: toolForm.responseJsonPointer.trim() || null,
          connectTimeoutMs: toolForm.connectTimeoutMs,
          readTimeoutMs: toolForm.readTimeoutMs,
          maxResponseBytes: toolForm.maxResponseBytes,
          maxOutputBytes: toolForm.maxOutputBytes,
          credentialHeader: toolForm.credentialHeader.trim() || null,
          credential: toolForm.credential,
          status: toolForm.status,
        }),
      },
    ))
    const index = tools.value.findIndex(({ id }) => id === saved.id)
    if (index >= 0) {
      tools.value[index] = saved
    } else {
      tools.value.unshift(saved)
    }
    resetToolForm()
    successMessage.value = toolId === undefined ? '工具已创建' : '工具已保存'
  } catch (error) {
    formError.value = error instanceof Error ? error.message : errorDetail(error)
    if (error instanceof ApiError) {
      formError.value = errorDetail(error)
    }
    toolForm.credential = ''
  } finally {
    isSaving.value = false
  }
}

/**
 * 使用空参数测试指定工具。
 *
 * @param tool 工具摘要
 */
async function testTool(tool: ToolSummary): Promise<void> {
  clearMessages()
  testingToolId.value = tool.id
  try {
    const result = await apiRequest<ToolTestResult>(
      `/api/admin/v1/tools/${tool.id}/test`,
      { method: 'POST' },
    )
    toolTestMessage.value = `HTTP ${result.statusCode} · 工具调用成功`
  } catch (error) {
    formError.value = errorDetail(error)
  } finally {
    testingToolId.value = undefined
  }
}

/**
 * 清空技能编辑表单。
 */
function resetSkillForm(): void {
  editingSkillId.value = undefined
  skillForm.manifest = JSON.stringify(DEFAULT_MANIFEST, null, 2)
  skillForm.status = 'ENABLED'
  clearMessages()
}

/**
 * 将技能摘要转换为声明式 Manifest。
 *
 * @param skill 技能摘要
 */
function editSkill(skill: SkillSummary): void {
  editingSkillId.value = skill.id
  skillForm.manifest = JSON.stringify({
    schemaVersion: 1,
    name: skill.name,
    description: skill.description ?? '',
    prompt: skill.prompt ?? '',
    knowledgeBaseIds: skill.knowledgeBaseIds ?? [],
    toolIds: skill.toolIds ?? [],
  }, null, 2)
  skillForm.status = skill.status
  clearMessages()
}

/**
 * 创建或更新声明式技能。
 */
async function saveSkill(): Promise<void> {
  clearMessages()
  isSaving.value = true
  try {
    const manifest = JSON.parse(skillForm.manifest) as unknown
    if (!manifest || Array.isArray(manifest) || typeof manifest !== 'object') {
      throw new Error('技能 Manifest 必须是 JSON 对象')
    }
    const skillId = editingSkillId.value
    const saved = await apiRequest<SkillSummary>(
      skillId === undefined ? '/api/admin/v1/skills' : `/api/admin/v1/skills/${skillId}`,
      {
        method: skillId === undefined ? 'POST' : 'PUT',
        body: JSON.stringify({
          manifest,
          status: skillForm.status,
        }),
      },
    )
    const index = skills.value.findIndex(({ id }) => id === saved.id)
    if (index >= 0) {
      skills.value[index] = saved
    } else {
      skills.value.unshift(saved)
    }
    resetSkillForm()
    successMessage.value = skillId === undefined ? '技能已导入' : '技能已保存'
  } catch (error) {
    formError.value = error instanceof SyntaxError
      ? '技能 Manifest 不是有效 JSON'
      : error instanceof Error
        ? error.message
        : errorDetail(error)
    if (error instanceof ApiError) {
      formError.value = errorDetail(error)
    }
  } finally {
    isSaving.value = false
  }
}

onMounted(loadPage)
</script>

<template>
  <main class="capability-workspace">
    <header class="workspace-header">
      <div class="workspace-heading">
        <span class="workspace-heading__icon">
          <Wrench v-if="props.resource === 'tools'" :size="18" />
          <Braces v-else :size="18" />
        </span>
        <div>
          <h1>{{ props.resource === 'tools' ? '工具管理' : '技能管理' }}</h1>
          <p>
            {{ props.resource === 'tools' ? '登记受控 HTTP 能力' : '维护声明式能力组合' }}
          </p>
        </div>
      </div>
    </header>

    <p v-if="pageError" class="workspace-error" role="alert">{{ pageError }}</p>

    <div v-if="isLoading" class="page-state" role="status" aria-live="polite">
      <LoaderCircle class="spin" :size="20" />
      <span>正在加载{{ props.resource === 'tools' ? '工具' : '技能' }}</span>
    </div>

    <div v-else-if="props.resource === 'tools'" class="workspace-layout">
      <aside class="item-sidebar" aria-label="HTTP 工具">
        <div class="section-heading">
          <div>
            <strong>HTTP 工具</strong>
            <span>{{ tools.length }} 项</span>
          </div>
          <button class="icon-button" type="button" title="新建工具" @click="resetToolForm">
            <Plus :size="16" />
          </button>
        </div>
        <div v-if="tools.length" class="item-list">
          <button
            v-for="tool in tools"
            :key="tool.id"
            class="item-row"
            :class="{ active: editingToolId === tool.id }"
            type="button"
            @click="editTool(tool)"
          >
            <span class="method-badge">{{ tool.method }}</span>
            <span class="item-copy">
              <strong>{{ tool.name }}</strong>
              <small>
                {{ tool.allowedHosts.join(', ') || '未配置主机' }}
                <template v-if="tool.credentialConfigured"> · 凭证已配置</template>
              </small>
            </span>
            <span class="status-dot" :class="{ disabled: tool.status === 'DISABLED' }" />
          </button>
        </div>
        <div v-else class="empty-state">
          <Wrench :size="20" />
          <strong>还没有 HTTP 工具</strong>
          <span>在右侧登记第一个受控目标。</span>
        </div>
      </aside>

      <section class="editor-content">
        <div class="content-heading">
          <div>
            <span class="eyebrow">HTTP Tool</span>
            <h2>{{ editingToolId === undefined ? '添加工具' : '编辑工具' }}</h2>
          </div>
          <span
            v-if="editingToolId !== undefined
              && tools.find(({ id }) => id === editingToolId)?.credentialConfigured"
            class="credential-status"
          >
            <KeyRound :size="13" />
            凭证已配置
          </span>
        </div>

        <form class="editor-form" data-testid="tool-form" @submit.prevent="saveTool">
          <label class="form-field">
            <span>名称 <small>必填</small></span>
            <input v-model="toolForm.name" name="toolName" required />
          </label>
          <label class="form-field">
            <span>请求方法</span>
            <select v-model="toolForm.method" name="method">
              <option value="GET">GET</option>
              <option value="POST">POST</option>
              <option value="PUT">PUT</option>
              <option value="PATCH">PATCH</option>
              <option value="DELETE">DELETE</option>
            </select>
          </label>
          <label class="form-field form-field--wide">
            <span>目标地址 <small v-pre>支持 {{parameter}}</small></span>
            <input v-model="toolForm.urlTemplate" name="urlTemplate" type="url" required />
          </label>
          <label class="form-field form-field--wide">
            <span>允许主机 <small>逗号分隔</small></span>
            <input v-model="toolForm.allowedHosts" name="allowedHosts" required />
          </label>
          <label class="form-field form-field--wide">
            <span>说明 <small>可选</small></span>
            <input v-model="toolForm.description" name="description" />
          </label>
          <label class="form-field">
            <span>请求头 JSON</span>
            <textarea v-model="toolForm.requestHeaders" name="requestHeaders" rows="5" />
          </label>
          <label class="form-field">
            <span>请求体 JSON</span>
            <textarea v-model="toolForm.requestBodyTemplate" name="requestBodyTemplate" rows="5" />
          </label>
          <label class="form-field">
            <span>凭证请求头 <small>留空可不使用凭证</small></span>
            <input v-model="toolForm.credentialHeader" name="credentialHeader" />
          </label>
          <label class="form-field">
            <span>服务端凭证 <small>{{ editingToolId ? '留空保留已有凭证' : '可选' }}</small></span>
            <input
              v-model="toolForm.credential"
              name="credential"
              type="password"
              autocomplete="new-password"
            />
          </label>
          <label class="form-field">
            <span>连接超时 <small>毫秒</small></span>
            <input v-model.number="toolForm.connectTimeoutMs" type="number" min="100" max="5000" />
          </label>
          <label class="form-field">
            <span>读取超时 <small>毫秒</small></span>
            <input v-model.number="toolForm.readTimeoutMs" type="number" min="100" max="30000" />
          </label>
          <label class="form-field">
            <span>响应体上限 <small>字节</small></span>
            <input
              v-model.number="toolForm.maxResponseBytes"
              type="number"
              min="1"
              max="1048576"
            />
          </label>
          <label class="form-field">
            <span>节点输出上限 <small>字节</small></span>
            <input
              v-model.number="toolForm.maxOutputBytes"
              type="number"
              min="1"
              max="262144"
            />
          </label>
          <label class="form-field">
            <span>响应 JSON Pointer <small>可选</small></span>
            <input v-model="toolForm.responseJsonPointer" name="responseJsonPointer" />
          </label>
          <label class="form-field">
            <span>状态</span>
            <select v-model="toolForm.status" name="toolStatus">
              <option value="ENABLED">启用</option>
              <option value="DISABLED">停用</option>
            </select>
          </label>

          <p v-if="formError" class="form-message error form-field--wide" role="alert">
            <CircleAlert :size="14" />
            {{ formError }}
          </p>
          <p
            v-else-if="successMessage || toolTestMessage"
            class="form-message success form-field--wide"
            role="status"
          >
            <CheckCircle2 :size="14" />
            {{ successMessage || toolTestMessage }}
          </p>

          <div class="form-actions form-field--wide">
            <button
              v-if="editingToolId !== undefined"
              class="secondary-button"
              type="button"
              :disabled="testingToolId !== undefined"
              @click="testTool(tools.find(({ id }) => id === editingToolId)!)"
            >
              <LoaderCircle
                v-if="testingToolId === editingToolId"
                class="spin"
                :size="15"
              />
              <FlaskConical v-else :size="15" />
              测试
            </button>
            <button class="secondary-button" type="button" @click="resetToolForm">
              <RotateCcw :size="15" />
              重置
            </button>
            <button class="primary-button" type="submit" :disabled="isSaving">
              <LoaderCircle v-if="isSaving" class="spin" :size="15" />
              <Plus v-else :size="15" />
              {{ isSaving ? '保存中' : toolSubmitLabel }}
            </button>
          </div>
        </form>
      </section>
    </div>

    <div v-else class="workspace-layout">
      <aside class="item-sidebar" aria-label="声明式技能">
        <div class="section-heading">
          <div>
            <strong>声明式技能</strong>
            <span>{{ skills.length }} 项</span>
          </div>
          <button class="icon-button" type="button" title="导入技能" @click="resetSkillForm">
            <Plus :size="16" />
          </button>
        </div>
        <div v-if="skills.length" class="item-list">
          <button
            v-for="skill in skills"
            :key="skill.id"
            class="item-row skill-row"
            :class="{ active: editingSkillId === skill.id }"
            type="button"
            @click="editSkill(skill)"
          >
            <span class="skill-icon"><Braces :size="15" /></span>
            <span class="item-copy">
              <strong>{{ skill.name }}</strong>
              <small>{{ skill.toolIds?.length ?? 0 }} 个工具 · {{ skill.knowledgeBaseIds?.length ?? 0 }} 个知识库</small>
            </span>
            <span class="status-dot" :class="{ disabled: skill.status === 'DISABLED' }" />
          </button>
        </div>
        <div v-else class="empty-state">
          <Braces :size="20" />
          <strong>还没有技能</strong>
          <span>在右侧导入声明式 Manifest。</span>
        </div>
      </aside>

      <section class="editor-content">
        <div class="content-heading">
          <div>
            <span class="eyebrow">Skill Manifest</span>
            <h2>{{ editingSkillId === undefined ? '导入技能' : '编辑技能' }}</h2>
          </div>
          <span class="manifest-status">
            <CheckCircle2 :size="13" />
            仅声明式
          </span>
        </div>

        <form class="skill-form" data-testid="skill-form" @submit.prevent="saveSkill">
          <label class="form-field manifest-field">
            <span>Manifest JSON <small>结构版本 1</small></span>
            <textarea
              v-model="skillForm.manifest"
              name="manifest"
              rows="20"
              spellcheck="false"
              required
            />
          </label>
          <label class="form-field status-field">
            <span>状态</span>
            <select v-model="skillForm.status" name="skillStatus">
              <option value="ENABLED">启用</option>
              <option value="DISABLED">停用</option>
            </select>
          </label>

          <p v-if="formError" class="form-message error" role="alert">
            <CircleAlert :size="14" />
            {{ formError }}
          </p>
          <p v-else-if="successMessage" class="form-message success" role="status">
            <CheckCircle2 :size="14" />
            {{ successMessage }}
          </p>

          <div class="form-actions">
            <button class="secondary-button" type="button" @click="resetSkillForm">
              <RotateCcw :size="15" />
              重置
            </button>
            <button class="primary-button" type="submit" :disabled="isSaving">
              <LoaderCircle v-if="isSaving" class="spin" :size="15" />
              <Plus v-else :size="15" />
              {{ isSaving ? '保存中' : skillSubmitLabel }}
            </button>
          </div>
        </form>
      </section>
    </div>

  </main>
</template>

<style scoped>
.capability-workspace {
  width: 100%;
  height: 100%;
  min-height: 0;
  display: grid;
  grid-template-rows: 58px minmax(0, 1fr);
  color: var(--color-ink);
  background: var(--color-canvas);
}

.workspace-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 18px;
  padding: 0 18px;
  background: var(--color-panel);
  border-bottom: 1px solid var(--color-line);
}

.workspace-heading,
.workspace-heading > div,
.section-heading,
.section-heading > div,
.content-heading,
.credential-status,
.manifest-status,
.form-actions,
.form-message {
  display: flex;
  align-items: center;
}

.workspace-heading {
  min-width: 0;
  gap: 9px;
}

.workspace-heading__icon {
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  color: #ffffff;
  background: var(--color-rail);
  border-radius: 6px;
}

.workspace-heading h1,
.workspace-heading p {
  margin: 0;
}

.workspace-heading h1 {
  font-size: 15px;
  line-height: 1.2;
}

.workspace-heading p {
  margin-top: 3px;
  color: var(--color-muted);
  font-size: 10px;
}

.workspace-layout {
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-columns: 280px minmax(0, 1fr);
}

.item-sidebar {
  min-height: 0;
  padding: 18px 12px;
  overflow: auto;
  background: #f3f6fb;
  border-right: 1px solid var(--color-line);
}

.section-heading {
  justify-content: space-between;
  padding: 0 4px 12px;
}

.section-heading > div {
  gap: 7px;
}

.section-heading strong {
  font-size: 12px;
}

.section-heading span {
  color: var(--color-muted);
  font-size: 10px;
}

.item-list {
  display: grid;
  gap: 5px;
}

.item-row {
  width: 100%;
  min-width: 0;
  display: grid;
  grid-template-columns: 44px minmax(0, 1fr) 8px;
  align-items: center;
  gap: 9px;
  padding: 9px;
  color: #46536a;
  background: transparent;
  border: 1px solid transparent;
  border-radius: 6px;
  text-align: left;
}

.item-row:hover,
.item-row.active {
  background: #ffffff;
  border-color: #dbe3ee;
}

.item-row.active {
  color: var(--color-accent-strong);
  box-shadow: 0 2px 8px rgba(31, 52, 48, 0.05);
}

.method-badge,
.skill-icon {
  height: 28px;
  display: grid;
  place-items: center;
  color: var(--color-accent-strong);
  background: var(--color-accent-soft);
  border-radius: 5px;
  font-size: 9px;
  font-weight: 800;
}

.skill-row {
  grid-template-columns: 32px minmax(0, 1fr) 8px;
}

.skill-icon {
  width: 32px;
}

.item-copy {
  min-width: 0;
}

.item-copy strong,
.item-copy small {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.item-copy strong {
  font-size: 12px;
}

.item-copy small {
  margin-top: 4px;
  color: var(--color-muted);
  font-size: 9px;
}

.status-dot {
  width: 7px;
  height: 7px;
  background: var(--color-accent);
  border-radius: 50%;
}

.status-dot.disabled {
  background: #a5afac;
}

.editor-content {
  min-width: 0;
  min-height: 0;
  padding: 22px 26px 36px;
  overflow: auto;
}

.content-heading,
.editor-form,
.skill-form {
  width: min(100%, 1040px);
  margin-right: auto;
  margin-left: auto;
}

.content-heading {
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 17px;
}

.eyebrow {
  color: var(--color-accent-strong);
  font-size: 9px;
  font-weight: 800;
  text-transform: uppercase;
}

.content-heading h2 {
  margin: 4px 0 0;
  font-size: 17px;
}

.credential-status,
.manifest-status {
  gap: 6px;
  padding: 6px 8px;
  color: #176e52;
  background: #eaf7f3;
  border: 1px solid #c7e7df;
  border-radius: 5px;
  font-size: 10px;
  font-weight: 700;
}

.editor-form {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px 16px;
}

.skill-form {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 180px;
  align-items: start;
  gap: 14px 18px;
}

.form-field {
  min-width: 0;
  display: grid;
  gap: 7px;
  color: #4d5a58;
  font-size: 11px;
  font-weight: 700;
}

.form-field > span {
  display: flex;
  justify-content: space-between;
  gap: 10px;
}

.form-field small {
  color: var(--color-subtle);
  font-size: 9px;
  font-weight: 500;
}

.form-field--wide,
.manifest-field {
  grid-column: 1 / -1;
}

.form-field input,
.form-field select,
.form-field textarea {
  width: 100%;
  min-width: 0;
  color: var(--color-ink);
  background: #ffffff;
  border: 1px solid #d7dfea;
  border-radius: 5px;
  font-size: 12px;
}

.form-field input,
.form-field select {
  height: 36px;
  padding: 0 10px;
}

.form-field textarea {
  min-height: 104px;
  padding: 10px;
  resize: vertical;
  line-height: 1.55;
}

.manifest-field textarea {
  min-height: 420px;
  font-family: "SFMono-Regular", Consolas, "Liberation Mono", monospace;
  font-size: 11px;
}

.status-field {
  grid-column: 2;
}

.form-actions {
  justify-content: flex-end;
  gap: 8px;
}

.skill-form .form-actions,
.skill-form .form-message {
  grid-column: 1 / -1;
}

.icon-button,
.primary-button,
.secondary-button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 6px;
}

.icon-button {
  width: 34px;
  height: 34px;
  color: #526078;
  background: #ffffff;
  border: 1px solid var(--color-line);
}

.primary-button,
.secondary-button {
  height: 34px;
  gap: 7px;
  padding: 0 12px;
  font-size: 12px;
  font-weight: 700;
}

.primary-button {
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 1px solid var(--color-accent-strong);
}

.secondary-button {
  color: #344054;
  background: #ffffff;
  border: 1px solid var(--color-line);
}

.primary-button:disabled,
.secondary-button:disabled,
.icon-button:disabled {
  opacity: 0.55;
}

.form-message {
  gap: 6px;
  margin: 0;
  padding: 8px 10px;
  border-radius: 5px;
  font-size: 11px;
}

.form-message.error,
.workspace-error {
  color: #9f342d;
  background: #fff1ef;
  border: 1px solid #f0cbc7;
}

.form-message.success {
  color: #35675f;
  background: #eaf7f3;
  border: 1px solid #c7e7df;
}

.workspace-error {
  position: fixed;
  top: 66px;
  right: 18px;
  z-index: 20;
  max-width: min(360px, calc(100vw - 36px));
  margin: 0;
  padding: 9px 10px;
  border-radius: 6px;
  font-size: 11px;
}

.empty-state,
.page-state {
  display: grid;
  place-content: center;
  justify-items: center;
  gap: 7px;
  color: var(--color-muted);
  font-size: 11px;
  text-align: center;
}

.empty-state {
  padding: 34px 12px;
}

.page-state {
  min-height: 0;
}

.spin {
  animation: spin 800ms linear infinite;
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

@media (prefers-reduced-motion: reduce) {
  .spin {
    animation: none;
  }
}

@media (max-width: 760px) {
  .workspace-header {
    padding: 0 10px;
  }

  .workspace-heading p {
    display: none;
  }

  .workspace-layout {
    grid-template-columns: 1fr;
    grid-template-rows: minmax(140px, 32vh) minmax(0, 1fr);
  }

  .item-sidebar {
    border-right: 0;
    border-bottom: 1px solid var(--color-line);
  }

  .editor-content {
    padding: 18px 14px 30px;
  }

  .editor-form,
  .skill-form {
    grid-template-columns: 1fr;
  }

  .form-field,
  .form-field--wide,
  .manifest-field,
  .status-field,
  .skill-form .form-actions,
  .skill-form .form-message {
    grid-column: 1;
  }

  .content-heading {
    align-items: flex-start;
  }

  .manifest-field textarea {
    min-height: 320px;
  }
}
</style>
