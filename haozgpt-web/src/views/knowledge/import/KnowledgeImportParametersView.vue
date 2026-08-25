<script setup lang="ts">
import { computed, inject, onMounted, reactive, ref, watch } from 'vue'
import {
  ArrowLeft,
  ArrowRight,
  LoaderCircle,
  Settings2,
} from '@lucide/vue'
import { useRouter } from 'vue-router'
import { apiErrorMessage, apiRequest } from '../../../api'
import {
  knowledgeImportContextKey,
  type KnowledgeChunkStrategy,
  type KnowledgeImportBatch,
  type KnowledgeImportMode,
  type KnowledgeParserFallbackPolicy,
  type KnowledgeParserType,
} from './knowledgeImportContext'

interface ModelOption {
  id: number
  name: string
  capability: 'CHAT' | 'EMBEDDING' | 'RERANK'
  status: 'ENABLED' | 'DISABLED'
}

interface ProviderSummary {
  models: ModelOption[]
}

interface MineruConfiguration {
  id: number
  name: string
  serviceType: 'MINERU'
  status: 'ENABLED' | 'DISABLED'
  testStatus: 'UNTESTED' | 'SUCCEEDED' | 'FAILED'
}

const providedImportContext = inject(knowledgeImportContextKey)
if (!providedImportContext) {
  throw new Error('知识导入参数步骤缺少批次上下文')
}
const importContext = providedImportContext

const router = useRouter()
const chatModels = ref<ModelOption[]>([])
const mineruConfigurations = ref<MineruConfiguration[]>([])
const isLoadingModels = ref(false)
const isSubmitting = ref(false)
const actionError = ref('')
const initializedBatchId = ref<number>()
const form = reactive({
  processingMode: 'CHUNK' as KnowledgeImportMode,
  chunkStrategy: 'PARAGRAPH' as KnowledgeChunkStrategy,
  maxTokens: 500,
  overlapTokens: 50,
  delimiterText: '',
  qaModelConfigId: '' as number | '',
  parserType: 'LOCAL' as KnowledgeParserType,
  parserServiceConfigId: '' as number | '',
  parserFallbackPolicy: 'FAIL' as KnowledgeParserFallbackPolicy,
})

const batch = computed(() => importContext.batch.value)

/**
 * 使用批次快照初始化参数表单。
 *
 * @param value 当前批次
 */
function initializeForm(value?: KnowledgeImportBatch): void {
  if (!value || initializedBatchId.value === value.id) {
    return
  }
  initializedBatchId.value = value.id
  form.processingMode = value.processingMode
  form.chunkStrategy = value.chunkStrategy
  form.maxTokens = value.maxTokens
  form.overlapTokens = value.overlapTokens
  form.delimiterText = value.delimiters.join('|')
  form.qaModelConfigId = value.qaModelConfigId ?? ''
  form.parserType = value.parserType ?? 'LOCAL'
  form.parserServiceConfigId = value.parserServiceConfigId ?? ''
  form.parserFallbackPolicy = value.parserFallbackPolicy ?? 'FAIL'
}

/**
 * 查询问答提取可用的对话模型。
 */
async function loadChatModels(): Promise<void> {
  isLoadingModels.value = true
  try {
    const providers = await apiRequest<ProviderSummary[]>('/api/admin/v1/model-providers')
    chatModels.value = providers.flatMap(provider => provider.models)
      .filter(model => model.capability === 'CHAT' && model.status === 'ENABLED')
  } catch (error) {
    actionError.value = apiErrorMessage(error, '无法加载问答提取模型')
  } finally {
    isLoadingModels.value = false
  }
}

/**
 * 查询已经启用并通过自检的 MinerU 配置。
 */
async function loadMineruConfigurations(): Promise<void> {
  try {
    const configurations = await apiRequest<MineruConfiguration[]>(
      '/api/admin/v1/operations/external-services?serviceType=MINERU',
    )
    mineruConfigurations.value = configurations.filter(configuration =>
      configuration.status === 'ENABLED' && configuration.testStatus === 'SUCCEEDED')
  } catch (error) {
    actionError.value = apiErrorMessage(error, '无法加载 MinerU 配置')
  }
}

/**
 * 返回参数校验错误，合法时返回空字符串。
 *
 * @return 校验错误
 */
function validationError(): string {
  if (!Number.isInteger(form.maxTokens) || form.maxTokens < 1 || form.maxTokens > 16000) {
    return '分块最大 Token 数必须是 1 到 16000 的整数'
  }
  if (!Number.isInteger(form.overlapTokens)
    || form.overlapTokens < 0
    || form.overlapTokens >= form.maxTokens) {
    return '重叠 Token 数必须是不小于 0 且小于分块长度的整数'
  }
  if (form.chunkStrategy === 'DELIMITER' && !form.delimiterText.trim()) {
    return '按指定分隔符分块时必须填写分隔符'
  }
  if (form.processingMode === 'QA' && !form.qaModelConfigId) {
    return '问答与提取必须选择一个可用的对话模型'
  }
  if (form.parserType === 'MINERU' && !form.parserServiceConfigId) {
    return '使用 MinerU 时必须选择一个已启用且通过自检的配置'
  }
  return ''
}

/**
 * 保存参数、启动预览并进入预览步骤。
 */
async function saveAndPreview(): Promise<void> {
  const current = batch.value
  if (!current || isSubmitting.value) {
    return
  }
  actionError.value = validationError()
  if (actionError.value) {
    return
  }
  isSubmitting.value = true
  try {
    const configured = await apiRequest<KnowledgeImportBatch>(
      `/api/admin/v1/knowledge-import-batches/${current.id}/parameters`,
      {
        method: 'PUT',
        body: JSON.stringify({
          processingMode: form.processingMode,
          chunkStrategy: form.chunkStrategy,
          maxTokens: Number(form.maxTokens),
          overlapTokens: Number(form.overlapTokens),
          delimiterText: form.chunkStrategy === 'DELIMITER'
            ? form.delimiterText
            : '',
          qaModelConfigId: form.processingMode === 'QA'
            ? Number(form.qaModelConfigId)
            : null,
          parserType: form.parserType,
          parserServiceConfigId: form.parserType === 'MINERU'
            ? Number(form.parserServiceConfigId)
            : null,
          parserFallbackPolicy: form.parserType === 'MINERU'
            ? form.parserFallbackPolicy
            : 'FAIL',
        }),
      },
    )
    importContext.replaceBatch(configured)
    const previewing = await apiRequest<KnowledgeImportBatch>(
      `/api/admin/v1/knowledge-import-batches/${current.id}/preview`,
      { method: 'POST' },
    )
    importContext.replaceBatch(previewing)
    await router.push({
      name: 'knowledge-import-preview',
      params: {
        knowledgeId: String(current.knowledgeBaseId),
        batchId: String(current.id),
      },
    })
  } catch (error) {
    actionError.value = apiErrorMessage(error, '保存参数或启动预览失败')
  } finally {
    isSubmitting.value = false
  }
}

/**
 * 返回文件步骤。
 */
async function backToFiles(): Promise<void> {
  const current = batch.value
  if (!current) {
    return
  }
  await router.push({
    name: 'knowledge-import-files',
    params: {
      knowledgeId: String(current.knowledgeBaseId),
      batchId: String(current.id),
    },
  })
}

watch(batch, initializeForm, { immediate: true })
onMounted(() => {
  void loadChatModels()
  void loadMineruConfigurations()
})
</script>

<template>
  <section class="import-step">
    <header class="import-step__heading">
      <div>
        <h1>参数设置</h1>
        <p>选择数据处理方式和分块策略。参数保存后由服务端生成可确认的数据预览。</p>
      </div>
      <Settings2 :size="20" />
    </header>

    <div class="import-step__section">
      <h2>文档解析器</h2>
      <p>预览和确认上传会固定使用同一解析器选择及非敏感配置快照。</p>
      <div class="import-option-grid import-option-grid--two">
        <label class="import-option">
          <input
            v-model="form.parserType"
            type="radio"
            value="LOCAL"
            data-testid="parser-type-local"
          />
          <span>
            <strong>本地解析</strong>
            <small>使用平台内置文档解析能力。</small>
          </span>
        </label>
        <label class="import-option">
          <input
            v-model="form.parserType"
            type="radio"
            value="MINERU"
            data-testid="parser-type-mineru"
          />
          <span>
            <strong>MinerU</strong>
            <small>使用已启用且通过自检的外部解析配置。</small>
          </span>
        </label>
      </div>
      <div v-if="form.parserType === 'MINERU'" class="import-field-grid parser-fields">
        <label class="import-field">
          MinerU 配置
          <select
            v-model="form.parserServiceConfigId"
            name="parserServiceConfigId"
          >
            <option value="">请选择 MinerU 配置</option>
            <option
              v-for="configuration in mineruConfigurations"
              :key="configuration.id"
              :value="configuration.id"
            >
              {{ configuration.name }}
            </option>
          </select>
        </label>
        <label class="import-field">
          解析失败策略
          <select
            v-model="form.parserFallbackPolicy"
            name="parserFallbackPolicy"
          >
            <option value="FAIL">终止当前文件处理</option>
            <option value="LOCAL">失败时回退本地解析</option>
          </select>
        </label>
      </div>
    </div>

    <div class="import-step__section">
      <h2>处理方式</h2>
      <p>分块存储保留原文分片；问答与提取会从原文中生成问答对，并保留来源关系。</p>
      <div class="import-option-grid import-option-grid--two">
        <label class="import-option">
          <input
            v-model="form.processingMode"
            type="radio"
            value="CHUNK"
            data-testid="processing-mode-chunk"
          />
          <span>
            <strong>分块存储</strong>
            <small>按原文结构切分并建立正文、标题索引。</small>
          </span>
        </label>
        <label class="import-option">
          <input
            v-model="form.processingMode"
            type="radio"
            value="QA"
            data-testid="processing-mode-qa"
          />
          <span>
            <strong>问答与提取</strong>
            <small>调用对话模型提取问答对，最终引用仍回到原始分片。</small>
          </span>
        </label>
      </div>
    </div>

    <div class="import-step__section">
      <h2>分块策略</h2>
      <p>所有策略都会使用 Token 上限保护，避免单个分片超过模型处理能力。</p>
      <div class="import-option-grid">
        <label class="import-option">
          <input
            v-model="form.chunkStrategy"
            type="radio"
            value="PARAGRAPH"
            data-testid="chunk-strategy-paragraph"
          />
          <span>
            <strong>段落分块</strong>
            <small>优先识别 Markdown 标题和自然段落，保留标题路径。</small>
          </span>
        </label>
        <label class="import-option">
          <input
            v-model="form.chunkStrategy"
            type="radio"
            value="LENGTH"
            data-testid="chunk-strategy-length"
          />
          <span>
            <strong>按长度分块</strong>
            <small>按照最大 Token 数和重叠长度稳定切分。</small>
          </span>
        </label>
        <label class="import-option">
          <input
            v-model="form.chunkStrategy"
            type="radio"
            value="DELIMITER"
            data-testid="chunk-strategy-delimiter"
          />
          <span>
            <strong>按指定分隔符</strong>
            <small>适合已经整理好的文本，用普通文本分隔符精确切分。</small>
          </span>
        </label>
      </div>
    </div>

    <div class="import-step__section">
      <h2>分块参数</h2>
      <div class="import-field-grid">
        <label class="import-field">
          最大 Token 数
          <input
            v-model.number="form.maxTokens"
            name="maxTokens"
            type="number"
            min="1"
            max="16000"
          />
          <small>单个分片的最大长度。</small>
        </label>
        <label class="import-field">
          重叠 Token 数
          <input
            v-model.number="form.overlapTokens"
            name="overlapTokens"
            type="number"
            min="0"
            :max="Math.max(0, form.maxTokens - 1)"
          />
          <small>相邻分片保留的上下文长度。</small>
        </label>
        <label v-if="form.chunkStrategy === 'DELIMITER'" class="import-field import-field--full">
          自定义分隔符
          <textarea
            v-model="form.delimiterText"
            name="delimiterText"
            maxlength="200"
            placeholder="例如：。|&#10;&#10;"
          />
          <small>
            使用 | 表示多个普通文本分隔符。避免使用 *()[]{} 等正则特殊符号。
          </small>
        </label>
        <label v-if="form.processingMode === 'QA'" class="import-field import-field--full">
          问答提取模型
          <select
            v-model="form.qaModelConfigId"
            name="qaModelConfigId"
            :disabled="isLoadingModels"
          >
            <option value="">请选择对话模型</option>
            <option v-for="model in chatModels" :key="model.id" :value="model.id">
              {{ model.name }}
            </option>
          </select>
          <small>
            预览阶段会产生模型调用；确认上传直接使用预览结果，不会重复提取。
          </small>
        </label>
      </div>
      <p v-if="actionError" class="import-step__error" role="alert">{{ actionError }}</p>
    </div>

    <footer class="import-step__actions">
      <button type="button" class="import-button" @click="backToFiles">
        <ArrowLeft :size="15" />
        返回文件
      </button>
      <button
        type="button"
        class="import-button import-button--primary"
        data-testid="parameters-next-button"
        :disabled="isSubmitting || !batch?.files.length"
        @click="saveAndPreview"
      >
        <LoaderCircle v-if="isSubmitting" class="spin" :size="15" />
        <template v-else>
          生成预览
          <ArrowRight :size="15" />
        </template>
      </button>
    </footer>
  </section>
</template>

<style scoped>
.import-option-grid--two {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}

.import-field--full {
  grid-column: 1 / -1;
}

.parser-fields {
  margin-top: 12px;
}

@media (max-width: 760px) {
  .import-option-grid--two {
    grid-template-columns: 1fr;
  }
}
</style>
