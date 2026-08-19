import { flushPromises, mount } from '@vue/test-utils'
import { ref } from 'vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import KnowledgeDatasetsView from './KnowledgeDatasetsView.vue'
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

describe('知识库数据集页面', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    vi.stubGlobal('confirm', vi.fn(() => true))
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('展示文档处理信息，并支持删除与删除失败重试', async () => {
    fetchMock.mockImplementation(async (input, options) => {
      const path = String(input)
      if (path.endsWith('/1/retry')) {
        return response(200, {
          id: 1,
          knowledgeBaseId: 7,
          fileName: 'failed.pdf',
          contentType: 'application/pdf',
          contentSize: 128,
          processingStatus: 'DELETING',
          retryable: false,
          activeIndexVersion: 2,
          chunkCount: 4,
          updatedAt: '2026-08-18T08:30:00Z',
        })
      }
      if (path.endsWith('/2') && options?.method === 'DELETE') {
        return response(202, {
          id: 2,
          knowledgeBaseId: 7,
          fileName: 'guide.md',
          contentType: 'text/markdown',
          contentSize: 256,
          processingStatus: 'DELETING',
          retryable: false,
          activeIndexVersion: 3,
          chunkCount: 8,
          updatedAt: '2026-08-18T08:35:00Z',
        })
      }
      return response(200, [
        {
          id: 1,
          knowledgeBaseId: 7,
          fileName: 'failed.pdf',
          contentType: 'application/pdf',
          contentSize: 128,
          processingStatus: 'DELETE_FAILED',
          failedStage: 'CLEANING_OBJECT',
          errorSummary: '对象存储服务暂时不可用',
          retryable: true,
          activeIndexVersion: 2,
          chunkCount: 4,
          attemptCount: 2,
          maxAttempts: 3,
          updatedAt: '2026-08-18T08:20:00Z',
        },
        {
          id: 2,
          knowledgeBaseId: 7,
          fileName: 'guide.md',
          contentType: 'text/markdown',
          contentSize: 256,
          processingStatus: 'AVAILABLE',
          retryable: false,
          activeIndexVersion: 3,
          chunkCount: 8,
          updatedAt: '2026-08-18T08:25:00Z',
        },
      ])
    })
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/knowledge/:knowledgeId/datasets', component: KnowledgeDatasetsView }],
    })
    await router.push('/knowledge/7/datasets')
    const knowledge = ref<KnowledgeBase>({
      id: 7,
      name: '产品手册',
      embeddingModelConfigId: 21,
      status: 'ACTIVE',
      activeIndexVersion: 3,
      embeddingRebuildStatus: 'IDLE',
    })
    const wrapper = mount(KnowledgeDatasetsView, {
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

    expect(wrapper.text()).toContain('删除失败')
    expect(wrapper.text()).toContain('对象存储服务暂时不可用')
    expect(wrapper.text()).toContain('已尝试 2/3 次')
    expect(wrapper.text()).toContain('4')
    expect(wrapper.text()).toContain('v2')

    await wrapper.get('[data-testid="retry-document-1"]').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/knowledge-documents/1/retry',
      expect.objectContaining({ method: 'POST' }),
    )
    expect(wrapper.get('[data-testid="document-status-1"]').text()).toContain('删除中')

    await wrapper.get('[data-testid="delete-document-2"]').trigger('click')
    await flushPromises()
    expect(confirm).toHaveBeenCalledWith(
      '删除文档“guide.md”？文档会立即退出检索，并异步清理原文件、分片和向量数据。',
    )
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/knowledge-documents/2',
      expect.objectContaining({ method: 'DELETE' }),
    )
    expect(wrapper.get('[data-testid="document-status-2"]').text()).toContain('删除中')
    wrapper.unmount()
  })

  it('使用 multipart 上传并自动轮询处理中的文档', async () => {
    vi.useFakeTimers()
    fetchMock
      .mockResolvedValueOnce(response(200, []))
      .mockResolvedValueOnce(response(201, {
        id: 3,
        knowledgeBaseId: 7,
        fileName: 'guide.md',
        contentType: 'text/markdown',
        contentSize: 12,
        processingStatus: 'PENDING',
        retryable: false,
        chunkCount: 0,
        updatedAt: '2026-08-18T08:40:00Z',
      }))
      .mockResolvedValueOnce(response(200, [{
        id: 3,
        knowledgeBaseId: 7,
        fileName: 'guide.md',
        contentType: 'text/markdown',
        contentSize: 12,
        processingStatus: 'AVAILABLE',
        retryable: false,
        activeIndexVersion: 4,
        chunkCount: 6,
        updatedAt: '2026-08-18T08:41:00Z',
      }]))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/knowledge/:knowledgeId/datasets', component: KnowledgeDatasetsView }],
    })
    await router.push('/knowledge/7/datasets')
    const knowledge = ref<KnowledgeBase>({
      id: 7,
      name: '产品手册',
      embeddingModelConfigId: 21,
      status: 'ACTIVE',
      embeddingRebuildStatus: 'IDLE',
    })
    const wrapper = mount(KnowledgeDatasetsView, {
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

    const file = new File(['# 使用说明'], 'guide.md', { type: 'text/markdown' })
    const fileInput = wrapper.get('input[name="documentFile"]')
    Object.defineProperty(fileInput.element, 'files', {
      configurable: true,
      value: [file],
    })
    await fileInput.trigger('change')
    await wrapper.get('[data-testid="upload-form"]').trigger('submit')
    await flushPromises()

    const [path, options] = fetchMock.mock.calls.at(1) ?? []
    expect(path).toBe('/api/admin/v1/knowledge-bases/7/documents')
    expect(options).toEqual(expect.objectContaining({
      credentials: 'include',
      method: 'POST',
    }))
    expect(options?.headers).toBeUndefined()
    expect(options?.body).toBeInstanceOf(FormData)
    expect((options?.body as FormData).get('file')).toBe(file)
    expect(wrapper.get('[data-testid="document-status-3"]').text()).toContain('待处理')

    await vi.advanceTimersByTimeAsync(3000)
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledTimes(3)
    expect(wrapper.get('[data-testid="document-status-3"]').text()).toContain('可用')
    expect(wrapper.text()).toContain('6')
    expect(wrapper.text()).toContain('v4')
    wrapper.unmount()
  })

  it('切换知识库时忽略旧文档请求的迟到响应', async () => {
    let resolveOldRequest: ((value: Response) => void) | undefined
    fetchMock.mockImplementationOnce(() => new Promise(resolve => {
      resolveOldRequest = resolve
    }))
    fetchMock.mockResolvedValueOnce(response(200, [{
      id: 8,
      knowledgeBaseId: 8,
      fileName: 'new.md',
      contentType: 'text/markdown',
      contentSize: 18,
      processingStatus: 'AVAILABLE',
      retryable: false,
      activeIndexVersion: 1,
      chunkCount: 2,
      updatedAt: '2026-08-18T08:45:00Z',
    }]))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/knowledge/:knowledgeId/datasets', component: KnowledgeDatasetsView }],
    })
    await router.push('/knowledge/7/datasets')
    const knowledge = ref<KnowledgeBase>({
      id: 7,
      name: '产品手册',
      embeddingModelConfigId: 21,
      status: 'ACTIVE',
      embeddingRebuildStatus: 'IDLE',
    })
    const wrapper = mount(KnowledgeDatasetsView, {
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

    await router.push('/knowledge/8/datasets')
    await flushPromises()
    resolveOldRequest?.(response(200, [{
      id: 7,
      knowledgeBaseId: 7,
      fileName: 'old.md',
      contentType: 'text/markdown',
      contentSize: 12,
      processingStatus: 'AVAILABLE',
      retryable: false,
      activeIndexVersion: 1,
      chunkCount: 1,
      updatedAt: '2026-08-18T08:44:00Z',
    }]))
    await flushPromises()

    expect(wrapper.text()).toContain('new.md')
    expect(wrapper.text()).not.toContain('old.md')
    wrapper.unmount()
  })
})
