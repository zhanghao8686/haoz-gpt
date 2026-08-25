<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { BarChart3, CircleAlert, Filter, LoaderCircle, RefreshCw } from '@lucide/vue'
import { apiErrorMessage, apiRequest } from '../../../api'

interface AnalyticsOverview {
  knowledgeBaseCount: number
  documentCount: number
  questionCount: number
  successfulAnswerCount: number
  hitCount: number
  noHitCount: number
  modelCallCount: number
  averageDurationMs: number
  feedbackCount: number
  failedRunCount: number
  cancelledRunCount: number
}

const filters = reactive({
  createdFrom: '',
  createdTo: '',
  agentId: '',
  channelId: '',
  knowledgeBaseId: '',
  subjectKeyHash: '',
})
const overview = ref<AnalyticsOverview>()
const isLoading = ref(false)
const pageError = ref('')

const metrics = computed(() => {
  if (!overview.value) {
    return []
  }
  return [
    ['知识库', overview.value.knowledgeBaseCount],
    ['文档', overview.value.documentCount],
    ['提问量', overview.value.questionCount],
    ['成功回答', overview.value.successfulAnswerCount],
    ['知识命中', overview.value.hitCount],
    ['知识未命中', overview.value.noHitCount],
    ['模型调用', overview.value.modelCallCount],
    ['平均耗时', `${overview.value.averageDurationMs} ms`],
    ['用户反馈', overview.value.feedbackCount],
    ['失败运行', overview.value.failedRunCount],
    ['取消运行', overview.value.cancelledRunCount],
  ]
})

/**
 * 将本地时间输入转换为后端接受的 ISO 时间。
 *
 * @param value 本地时间输入值
 * @return ISO 时间或空值
 */
function toIsoDateTime(value: string): string {
  return value ? new Date(value).toISOString() : ''
}

/**
 * 按当前筛选条件查询持久化问答统计。
 */
async function loadOverview(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  const query = new URLSearchParams()
  const values = {
    ...filters,
    createdFrom: toIsoDateTime(filters.createdFrom),
    createdTo: toIsoDateTime(filters.createdTo),
  }
  Object.entries(values).forEach(([key, value]) => {
    if (value) {
      query.set(key, value)
    }
  })
  try {
    overview.value = await apiRequest<AnalyticsOverview>(
      `/api/admin/v1/analytics/overview?${query}`,
    )
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载问答统计')
  } finally {
    isLoading.value = false
  }
}

onMounted(loadOverview)
</script>

<template>
  <section class="analytics-page">
    <header class="analytics-page__title">
      <div>
        <h1>问答统计</h1>
        <p>基于运行、知识使用和反馈事实聚合</p>
      </div>
      <button
        type="button"
        title="刷新统计"
        aria-label="刷新统计"
        :disabled="isLoading"
        @click="loadOverview"
      >
        <RefreshCw :class="{ spin: isLoading }" :size="16" />
      </button>
    </header>

    <form
      class="analytics-page__filters"
      data-testid="analytics-filter"
      @submit.prevent="loadOverview"
    >
      <label>
        开始时间
        <input v-model="filters.createdFrom" name="createdFrom" type="datetime-local">
      </label>
      <label>
        结束时间
        <input v-model="filters.createdTo" name="createdTo" type="datetime-local">
      </label>
      <label>
        Agent ID
        <input v-model="filters.agentId" name="agentId" type="number" min="1">
      </label>
      <label>
        渠道 ID
        <input v-model="filters.channelId" name="channelId" type="number" min="1">
      </label>
      <label>
        知识库 ID
        <input
          v-model="filters.knowledgeBaseId"
          name="knowledgeBaseId"
          type="number"
          min="1"
        >
      </label>
      <label>
        主体摘要
        <input
          v-model.trim="filters.subjectKeyHash"
          name="subjectKeyHash"
          maxlength="64"
        >
      </label>
      <button type="submit" :disabled="isLoading">
        <Filter :size="15" />
        筛选
      </button>
    </form>

    <p v-if="pageError" class="analytics-page__error" role="alert">
      <CircleAlert :size="16" />
      {{ pageError }}
    </p>

    <div v-if="isLoading && !overview" class="analytics-page__state">
      <LoaderCircle class="spin" :size="20" />
      正在加载统计
    </div>

    <table v-else-if="overview" class="analytics-page__metrics">
      <thead>
        <tr>
          <th>指标</th>
          <th>数值</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="[label, value] in metrics" :key="label">
          <td>
            <BarChart3 :size="15" />
            {{ label }}
          </td>
          <td>{{ value }}</td>
        </tr>
      </tbody>
    </table>
  </section>
</template>

<style scoped>
.analytics-page {
  max-width: 1120px;
  min-width: 0;
  margin: 0 auto;
  padding: 22px;
}

.analytics-page__title {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 18px;
}

.analytics-page__title h1 {
  margin: 0;
  color: var(--color-ink);
  font-size: 18px;
}

.analytics-page__title p {
  margin: 5px 0 0;
  color: var(--color-subtle);
  font-size: 10px;
}

.analytics-page__title button {
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  color: #596579;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}

.analytics-page__filters {
  display: grid;
  grid-template-columns: repeat(3, minmax(140px, 1fr)) 84px;
  align-items: end;
  gap: 10px;
  padding: 14px;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
}

.analytics-page__filters label {
  display: grid;
  gap: 5px;
  color: #667085;
  font-size: 9px;
  font-weight: 700;
}

.analytics-page__filters input,
.analytics-page__filters button {
  height: 34px;
  border-radius: 5px;
  font-size: 10px;
}

.analytics-page__filters input {
  min-width: 0;
  padding: 0 9px;
  color: var(--color-ink);
  background: #ffffff;
  border: 1px solid #d9e0ea;
}

.analytics-page__filters button {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 0;
  font-weight: 700;
}

.analytics-page__metrics {
  width: 100%;
  margin-top: 14px;
  overflow: hidden;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-collapse: separate;
  border-spacing: 0;
  border-radius: 7px;
  font-size: 10px;
}

.analytics-page__metrics th,
.analytics-page__metrics td {
  padding: 10px 12px;
  text-align: left;
  border-bottom: 1px solid #edf0f5;
}

.analytics-page__metrics th {
  color: #667085;
  background: #fafbfc;
  font-size: 9px;
}

.analytics-page__metrics td:first-child {
  display: flex;
  align-items: center;
  gap: 7px;
  color: #596579;
}

.analytics-page__metrics td:last-child {
  color: var(--color-ink);
  font-size: 13px;
  font-weight: 800;
}

.analytics-page__metrics tr:last-child td {
  border-bottom: 0;
}

.analytics-page__error,
.analytics-page__state {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 14px 0 0;
  padding: 12px;
  border-radius: 6px;
  font-size: 10px;
}

.analytics-page__error {
  color: #8e2e27;
  background: #fff7f5;
  border: 1px solid #f0d4cf;
}

.analytics-page__state {
  justify-content: center;
  color: #667085;
}

@media (max-width: 900px) {
  .analytics-page__filters {
    grid-template-columns: repeat(2, minmax(130px, 1fr));
  }
}

@media (max-width: 560px) {
  .analytics-page {
    padding: 14px;
  }

  .analytics-page__filters {
    grid-template-columns: 1fr;
  }
}
</style>
