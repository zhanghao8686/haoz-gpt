import { flushPromises, mount } from '@vue/test-utils'
import { ref } from 'vue'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import KnowledgeSettingsView from './KnowledgeSettingsView.vue'
import { knowledgeContextKey, type KnowledgeBase } from './knowledgeContext'

const fetchMock = vi.fn<typeof fetch>()

/**
 * 创建 JSON Fetch 响应。
 *
 * @param status HTTP 状态码
 * @param body JSON 响应
 * @return Fetch 响应
 */
function response(status: number, body: unknown): Response {
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: { get: () => 'application/json' },
    json: async () => body,
  } as unknown as Response
}

describe('知识库设置页面', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    vi.stubGlobal('confirm', vi.fn(() => true))
  })

  it('更新基础设置，并在明确确认后归档知识库', async () => {
    fetchMock.mockImplementation(async (input, options) => {
      const path = String(input)
      if (path.endsWith('/model-providers')) {
        return response(200, [{
          models: [
            { id: 21, name: '知识向量', capability: 'EMBEDDING', status: 'ENABLED' },
            { id: 22, name: '新版向量', capability: 'EMBEDDING', status: 'ENABLED' },
          ],
        }])
      }
      const request = JSON.parse(String(options?.body)) as { status: string }
      return response(200, {
        id: 7,
        name: '新版产品手册',
        description: '更新说明',
        embeddingModelConfigId: request.status === 'ARCHIVED' ? 21 : 21,
        pendingEmbeddingModelConfigId: request.status === 'ARCHIVED' ? undefined : 22,
        status: request.status,
        activeIndexVersion: 3,
        embeddingRebuildStatus: request.status === 'ARCHIVED' ? 'PENDING' : 'PENDING',
      })
    })
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/knowledge', component: { template: '<div>列表</div>' } },
        { path: '/knowledge/:knowledgeId/settings', component: KnowledgeSettingsView },
      ],
    })
    await router.push('/knowledge/7/settings')
    const knowledge = ref<KnowledgeBase>({
      id: 7,
      name: '产品手册',
      description: '产品资料',
      embeddingModelConfigId: 21,
      status: 'ACTIVE',
      activeIndexVersion: 3,
      embeddingRebuildStatus: 'IDLE',
    })
    const replaceKnowledge = vi.fn((value: KnowledgeBase) => {
      knowledge.value = value
    })
    const wrapper = mount(KnowledgeSettingsView, {
      global: {
        plugins: [router],
        provide: {
          [knowledgeContextKey as symbol]: {
            knowledge,
            refreshKnowledge: vi.fn(),
            replaceKnowledge,
          },
        },
      },
    })
    await flushPromises()

    await wrapper.get('input[name="knowledgeName"]').setValue('新版产品手册')
    await wrapper.get('textarea[name="knowledgeDescription"]').setValue('更新说明')
    await wrapper.get('select[name="embeddingModelConfigId"]').setValue('22')
    await wrapper.get('[data-testid="knowledge-settings-form"]').trigger('submit')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/knowledge-bases/7',
      expect.objectContaining({
        method: 'PUT',
        body: JSON.stringify({
          name: '新版产品手册',
          description: '更新说明',
          status: 'ACTIVE',
          embeddingModelConfigId: 22,
        }),
      }),
    )
    expect(replaceKnowledge).toHaveBeenCalled()

    await wrapper.get('[data-testid="archive-knowledge-button"]').trigger('click')
    await flushPromises()

    expect(confirm).toHaveBeenCalledWith(
      '归档知识库“新版产品手册”？归档后不能再被新 Agent 绑定，已有历史数据会保留。',
    )
    expect(router.currentRoute.value.fullPath).toBe('/knowledge')
  })

  it('模型暂时不可用时仍允许保存名称和说明', async () => {
    fetchMock.mockImplementation(async (input, options) => {
      if (String(input).endsWith('/model-providers')) {
        return response(200, [])
      }
      return response(200, {
        id: 7,
        name: '内部资料',
        description: '只更新说明',
        embeddingModelConfigId: 21,
        status: 'ACTIVE',
        embeddingRebuildStatus: 'IDLE',
        requestBody: options?.body,
      })
    })
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/knowledge/:knowledgeId/settings', component: KnowledgeSettingsView }],
    })
    await router.push('/knowledge/7/settings')
    const knowledge = ref<KnowledgeBase>({
      id: 7,
      name: '产品手册',
      embeddingModelConfigId: 21,
      status: 'ACTIVE',
      embeddingRebuildStatus: 'IDLE',
    })
    const wrapper = mount(KnowledgeSettingsView, {
      global: {
        plugins: [router],
        provide: {
          [knowledgeContextKey as symbol]: {
            knowledge,
            refreshKnowledge: vi.fn(),
            replaceKnowledge: vi.fn(),
          },
        },
      },
    })
    await flushPromises()

    await wrapper.get('input[name="knowledgeName"]').setValue('内部资料')
    const saveButton = wrapper.get('[data-testid="knowledge-settings-form"] button[type="submit"]')
    expect(saveButton.attributes('disabled')).toBeUndefined()
    await wrapper.get('[data-testid="knowledge-settings-form"]').trigger('submit')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/knowledge-bases/7',
      expect.objectContaining({
        method: 'PUT',
        body: JSON.stringify({
          name: '内部资料',
          description: '',
          status: 'ACTIVE',
          embeddingModelConfigId: 21,
        }),
      }),
    )
  })
})
