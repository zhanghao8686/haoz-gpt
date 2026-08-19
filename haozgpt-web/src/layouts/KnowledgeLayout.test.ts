import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, inject } from 'vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import { knowledgeContextKey } from '../views/knowledge/knowledgeContext'
import KnowledgeLayout from './KnowledgeLayout.vue'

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

describe('知识库详情布局', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('只加载一次知识库详情并提供三个稳定子页面', async () => {
    fetchMock.mockResolvedValueOnce(response(200, {
      id: 7,
      name: '产品手册',
      description: '产品资料',
      embeddingModelConfigId: 21,
      status: 'ACTIVE',
      activeIndexVersion: 3,
      embeddingRebuildStatus: 'IDLE',
    }))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{
        path: '/knowledge/:knowledgeId',
        component: KnowledgeLayout,
        children: [
          { path: 'datasets', component: { template: '<div>数据集内容</div>' } },
          { path: 'search', component: { template: '<div>检索内容</div>' } },
          { path: 'settings', component: { template: '<div>设置内容</div>' } },
        ],
      }],
    })
    await router.push('/knowledge/7/datasets')
    const wrapper = mount({ template: '<RouterView />' }, {
      global: { plugins: [router] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('产品手册')
    expect(wrapper.text()).toContain('索引 v3')
    expect(wrapper.get('[data-testid="knowledge-nav-datasets"]').attributes('href'))
      .toBe('/knowledge/7/datasets')
    expect(wrapper.get('[data-testid="knowledge-nav-search"]').attributes('href'))
      .toBe('/knowledge/7/search')
    expect(wrapper.get('[data-testid="knowledge-nav-settings"]').attributes('href'))
      .toBe('/knowledge/7/settings')
    expect(wrapper.text()).toContain('数据集内容')

    await router.push('/knowledge/7/search')
    await flushPromises()

    expect(wrapper.text()).toContain('检索内容')
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it('索引重建期间轮询详情直到进入最终状态', async () => {
    vi.useFakeTimers()
    fetchMock
      .mockResolvedValueOnce(response(200, {
        id: 7,
        name: '产品手册',
        embeddingModelConfigId: 21,
        status: 'ACTIVE',
        activeIndexVersion: 3,
        pendingEmbeddingModelConfigId: 22,
        embeddingRebuildStatus: 'PENDING',
      }))
      .mockResolvedValueOnce(response(200, {
        id: 7,
        name: '产品手册',
        embeddingModelConfigId: 22,
        status: 'ACTIVE',
        activeIndexVersion: 4,
        embeddingRebuildStatus: 'IDLE',
      }))
    const StatusView = defineComponent({
      setup() {
        return { knowledgeContext: inject(knowledgeContextKey) }
      },
      template: `
        <div data-testid="rebuild-status">
          {{ knowledgeContext?.knowledge.value?.embeddingRebuildStatus }}
        </div>
      `,
    })
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{
        path: '/knowledge/:knowledgeId',
        component: KnowledgeLayout,
        children: [{ path: 'settings', component: StatusView }],
      }],
    })
    await router.push('/knowledge/7/settings')
    const wrapper = mount({ template: '<RouterView />' }, {
      global: { plugins: [router] },
    })
    await flushPromises()

    expect(wrapper.get('[data-testid="rebuild-status"]').text()).toBe('PENDING')
    await vi.advanceTimersByTimeAsync(3000)
    await flushPromises()

    expect(wrapper.get('[data-testid="rebuild-status"]').text()).toBe('IDLE')
    expect(fetchMock).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })
})
