import { flushPromises, mount } from '@vue/test-utils'
import { ref } from 'vue'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import KnowledgeSearchView from './KnowledgeSearchView.vue'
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

describe('知识库检索页面', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
  })

  it('默认绑定当前知识库并复用真实检索接口', async () => {
    fetchMock.mockImplementation(async (input) => {
      if (String(input).endsWith('/model-providers')) {
        return response(200, [{
          models: [{ id: 31, name: '排序模型', capability: 'RERANK', status: 'ENABLED' }],
        }])
      }
      return response(200, {
        insufficient: false,
        citations: [{
          documentId: 41,
          documentName: 'guide.md',
          headingPath: '账号 / 密码',
          chunkId: 91,
          content: '管理员可以重新初始化密码。',
          position: 2,
          tokenCount: 28,
          indexVersion: 4,
          semanticScore: 0.88,
          keywordScore: 0.75,
          rrfScore: 0.032,
          rerankScore: 0.93,
          finalScoreType: 'RERANK',
        }],
      })
    })
    const knowledge = ref<KnowledgeBase>({
      id: 7,
      name: '产品手册',
      embeddingModelConfigId: 21,
      status: 'ACTIVE',
      embeddingRebuildStatus: 'IDLE',
    })
    const wrapper = mount(KnowledgeSearchView, {
      global: {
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

    expect(wrapper.get('input[name="retrievalKnowledgeBaseIds"]').element)
      .toMatchObject({ checked: true })
    expect(wrapper.get('input[name="retrievalKnowledgeBaseIds"]').attributes('disabled'))
      .toBeDefined()
    await wrapper.get('textarea[name="retrievalQuery"]').setValue('如何重置密码？')
    await wrapper.get('[data-testid="retrieval-form"]').trigger('submit')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/knowledge-search',
      expect.objectContaining({
        method: 'POST',
        body: expect.stringContaining('"knowledgeBaseIds":[7]'),
      }),
    )
    expect(wrapper.text()).toContain('guide.md')
    expect(wrapper.text()).toContain('账号 / 密码')
    expect(wrapper.text()).toContain('第 3 个分片')
    expect(wrapper.text()).not.toContain('分片 91')
    expect(wrapper.text()).toContain('索引 v4')
    expect(wrapper.text()).toContain('RERANK 0.930')
  })

  it('未执行重排时可以渲染后端返回的空分数', async () => {
    fetchMock.mockImplementation(async (input) => {
      if (String(input).endsWith('/model-providers')) {
        return response(200, [])
      }
      return response(200, {
        insufficient: false,
        citations: [{
          documentId: 41,
          documentName: 'guide.md',
          headingPath: '快速开始',
          chunkId: 91,
          content: '真实检索结果。',
          position: 2,
          tokenCount: 28,
          indexVersion: 4,
          semanticScore: 0.88,
          keywordScore: 0.75,
          rrfScore: 0.032,
          rerankScore: null,
          finalScoreType: 'RRF',
        }],
      })
    })
    const knowledge = ref<KnowledgeBase>({
      id: 7,
      name: '产品手册',
      embeddingModelConfigId: 21,
      status: 'ACTIVE',
      embeddingRebuildStatus: 'IDLE',
    })
    const wrapper = mount(KnowledgeSearchView, {
      global: {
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

    await wrapper.get('textarea[name="retrievalQuery"]').setValue('如何开始？')
    await wrapper.get('[data-testid="retrieval-form"]').trigger('submit')
    await flushPromises()

    expect(wrapper.text()).toContain('guide.md')
    expect(wrapper.text()).toContain('RRF 0.032')
    expect(wrapper.get('.citation-scores').text()).not.toContain('Rerank')
  })

  it('没有可靠候选时展示明确空结果', async () => {
    fetchMock.mockImplementation(async (input) => {
      if (String(input).endsWith('/model-providers')) {
        return response(200, [])
      }
      return response(200, { insufficient: true, citations: [] })
    })
    const knowledge = ref<KnowledgeBase>({
      id: 7,
      name: '产品手册',
      embeddingModelConfigId: 21,
      status: 'ACTIVE',
      embeddingRebuildStatus: 'IDLE',
    })
    const wrapper = mount(KnowledgeSearchView, {
      global: {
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

    await wrapper.get('textarea[name="retrievalQuery"]').setValue('不存在的问题')
    await wrapper.get('[data-testid="retrieval-form"]').trigger('submit')
    await flushPromises()

    expect(wrapper.get('[data-testid="knowledge-insufficient"]').text())
      .toContain('没有找到达到条件的可靠引用')
  })

  it('检索失败时展示 Problem Details 请求标识', async () => {
    fetchMock
      .mockResolvedValueOnce(response(200, []))
      .mockResolvedValueOnce(response(503, {
        title: '检索服务不可用',
        detail: '向量服务暂时不可用',
        status: 503,
        requestId: 'request-knowledge-search',
      }))
    const knowledge = ref<KnowledgeBase>({
      id: 7,
      name: '产品手册',
      embeddingModelConfigId: 21,
      status: 'ACTIVE',
      embeddingRebuildStatus: 'IDLE',
    })
    const wrapper = mount(KnowledgeSearchView, {
      global: {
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

    await wrapper.get('textarea[name="retrievalQuery"]').setValue('服务是否可用？')
    await wrapper.get('[data-testid="retrieval-form"]').trigger('submit')
    await flushPromises()

    expect(wrapper.get('[role="alert"]').text())
      .toContain('向量服务暂时不可用（请求标识：request-knowledge-search）')
  })
})
