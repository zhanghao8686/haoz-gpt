import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import KnowledgeListView from './KnowledgeListView.vue'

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

describe('知识库列表页面', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
  })

  it('支持搜索与创建，并在创建成功后进入数据集页面', async () => {
    fetchMock.mockImplementation(async (input, options) => {
      const path = String(input)
      if (path === '/api/admin/v1/knowledge-bases' && options?.method === 'POST') {
        return response(201, {
          id: 13,
          name: '研发资料',
          description: '工程规范',
          embeddingModelConfigId: 21,
          status: 'ACTIVE',
          embeddingRebuildStatus: 'IDLE',
        })
      }
      if (path === '/api/admin/v1/knowledge-bases') {
        return response(200, [
          {
            id: 7,
            name: '产品手册',
            description: '产品资料',
            embeddingModelConfigId: 21,
            status: 'ACTIVE',
            activeIndexVersion: 3,
            embeddingRebuildStatus: 'IDLE',
          },
          {
            id: 8,
            name: '历史规范',
            embeddingModelConfigId: 21,
            status: 'ARCHIVED',
            embeddingRebuildStatus: 'IDLE',
          },
        ])
      }
      return response(200, [{
        models: [
          { id: 21, name: '知识向量', capability: 'EMBEDDING', status: 'ENABLED' },
          { id: 22, name: '对话模型', capability: 'CHAT', status: 'ENABLED' },
        ],
      }])
    })
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/knowledge', component: KnowledgeListView },
        { path: '/knowledge/:knowledgeId/datasets', component: { template: '<div>数据集</div>' } },
      ],
    })
    await router.push('/knowledge')
    const wrapper = mount(KnowledgeListView, {
      global: { plugins: [router] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('产品手册')
    expect(wrapper.text()).toContain('已归档')
    expect(wrapper.get('a[href="/knowledge/8/settings"]').attributes('href'))
      .toBe('/knowledge/8/settings')
    await wrapper.get('input[type="search"]').setValue('产品')
    expect(wrapper.text()).toContain('产品手册')
    expect(wrapper.text()).not.toContain('历史规范')

    await wrapper.get('[data-testid="new-knowledge-button"]').trigger('click')
    await wrapper.get('input[name="knowledgeName"]').setValue('研发资料')
    await wrapper.get('textarea[name="knowledgeDescription"]').setValue('工程规范')
    await wrapper.get('select[name="embeddingModelConfigId"]').setValue('21')
    await wrapper.get('[data-testid="knowledge-create-form"]').trigger('submit')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/knowledge-bases',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({
          name: '研发资料',
          description: '工程规范',
          embeddingModelConfigId: 21,
        }),
      }),
    )
    expect(router.currentRoute.value.fullPath).toBe('/knowledge/13/datasets')
  })

  it('创建知识库时要求填写说明', async () => {
    fetchMock.mockImplementation(async input => {
      if (String(input) === '/api/admin/v1/knowledge-bases') {
        return response(200, [])
      }
      return response(200, [{
        models: [
          { id: 21, name: '知识向量', capability: 'EMBEDDING', status: 'ENABLED' },
        ],
      }])
    })
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/knowledge', component: KnowledgeListView }],
    })
    await router.push('/knowledge')
    const wrapper = mount(KnowledgeListView, {
      global: { plugins: [router] },
    })
    await flushPromises()

    await wrapper.get('[data-testid="new-knowledge-button"]').trigger('click')

    expect(wrapper.get('textarea[name="knowledgeDescription"]').attributes('required'))
      .toBeDefined()
  })
})
