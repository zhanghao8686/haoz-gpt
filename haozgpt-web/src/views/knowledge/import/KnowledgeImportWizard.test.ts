import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent } from 'vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter, type RouteRecordRaw } from 'vue-router'
import KnowledgeImportConfirmView from './KnowledgeImportConfirmView.vue'
import KnowledgeImportFilesView from './KnowledgeImportFilesView.vue'
import KnowledgeImportParametersView from './KnowledgeImportParametersView.vue'
import KnowledgeImportPreviewView from './KnowledgeImportPreviewView.vue'
import KnowledgeImportWizardLayout from './KnowledgeImportWizardLayout.vue'

const fetchMock = vi.fn<typeof fetch>()
const TestRoot = defineComponent({ template: '<RouterView />' })
const EmptyView = defineComponent({ template: '<div>数据集</div>' })

/**
 * 创建 JSON Fetch 响应。
 *
 * @param status HTTP 状态码
 * @param body JSON 响应
 * @return Fetch 响应
 */
function response(status: number, body?: unknown): Response {
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: { get: () => body === undefined ? null : 'application/json' },
    json: async () => body,
  } as unknown as Response
}

/**
 * 创建导入批次测试数据。
 *
 * @param overrides 需要覆盖的字段
 * @return 完整批次
 */
function batch(overrides: Record<string, unknown> = {}) {
  return {
    id: 1,
    knowledgeBaseId: 7,
    status: 'DRAFT',
    processingMode: 'CHUNK',
    chunkStrategy: 'PARAGRAPH',
    maxTokens: 500,
    overlapTokens: 50,
    delimiters: [],
    parserType: 'LOCAL',
    parserServiceConfigId: null,
    parserFallbackPolicy: 'FAIL',
    previewGeneration: 0,
    expiresAt: '2026-08-20T12:00:00Z',
    createdAt: '2026-08-19T12:00:00Z',
    updatedAt: '2026-08-19T12:00:00Z',
    files: [],
    ...overrides,
  }
}

/**
 * 创建包含四步页面的测试路由。
 *
 * @return 测试路由
 */
function createWizardRouter() {
  const routes: RouteRecordRaw[] = [
    {
      path: '/knowledge/:knowledgeId/datasets',
      name: 'knowledge-datasets',
      component: EmptyView,
    },
    {
      path: '/knowledge/:knowledgeId/datasets/import',
      component: KnowledgeImportWizardLayout,
      children: [
        {
          path: '',
          name: 'knowledge-import-start',
          component: KnowledgeImportFilesView,
        },
        {
          path: ':batchId/files',
          name: 'knowledge-import-files',
          component: KnowledgeImportFilesView,
        },
        {
          path: ':batchId/parameters',
          name: 'knowledge-import-parameters',
          component: KnowledgeImportParametersView,
        },
        {
          path: ':batchId/preview',
          name: 'knowledge-import-preview',
          component: KnowledgeImportPreviewView,
        },
        {
          path: ':batchId/confirm',
          name: 'knowledge-import-confirm',
          component: KnowledgeImportConfirmView,
        },
      ],
    },
  ]
  return createRouter({ history: createMemoryHistory(), routes })
}

describe('知识导入四步向导', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    vi.stubGlobal('confirm', vi.fn(() => true))
    vi.stubGlobal('crypto', { randomUUID: vi.fn(() => '11111111-1111-4111-8111-111111111111') })
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('创建批次后上传多份文件并进入参数设置', async () => {
    let currentBatch = batch()
    fetchMock.mockImplementation(async (input, options) => {
      const path = String(input)
      if (path.endsWith('/import-batches') && options?.method === 'POST') {
        return response(201, currentBatch)
      }
      if (path.endsWith('/files') && options?.method === 'POST') {
        currentBatch = batch({
          files: [
            {
              id: 11,
              fileOrder: 1,
              fileName: 'guide.md',
              contentType: 'text/markdown',
              contentSize: 12,
              validationStatus: 'VALID',
              previewStatus: 'PENDING',
              previewGeneration: 0,
              previewItemCount: 0,
              qaPairCount: 0,
              updatedAt: '2026-08-19T12:01:00Z',
            },
            {
              id: 12,
              fileOrder: 2,
              fileName: 'faq.txt',
              contentType: 'text/plain',
              contentSize: 8,
              validationStatus: 'VALID',
              previewStatus: 'PENDING',
              previewGeneration: 0,
              previewItemCount: 0,
              qaPairCount: 0,
              updatedAt: '2026-08-19T12:01:00Z',
            },
          ],
        })
        return response(200, currentBatch)
      }
      return response(200, currentBatch)
    })
    const router = createWizardRouter()
    await router.push('/knowledge/7/datasets/import')
    const wrapper = mount(TestRoot, { global: { plugins: [router] } })
    await flushPromises()

    expect(router.currentRoute.value.fullPath)
      .toBe('/knowledge/7/datasets/import/1/files')

    const files = [
      new File(['# 使用说明'], 'guide.md', { type: 'text/markdown' }),
      new File(['常见问题'], 'faq.txt', { type: 'text/plain' }),
    ]
    const input = wrapper.get('[data-testid="knowledge-import-file-input"]')
    Object.defineProperty(input.element, 'files', {
      configurable: true,
      value: files,
    })
    await input.trigger('change')
    await wrapper.get('[data-testid="upload-import-files"]').trigger('click')
    await flushPromises()

    const uploadCall = fetchMock.mock.calls.find(([path, options]) =>
      String(path).endsWith('/files') && options?.method === 'POST',
    )
    expect(uploadCall?.[1]?.body).toBeInstanceOf(FormData)
    expect((uploadCall?.[1]?.body as FormData).getAll('files')).toEqual(files)
    expect(wrapper.text()).toContain('guide.md')
    expect(wrapper.text()).toContain('faq.txt')

    await wrapper.get('[data-testid="files-next-button"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.name).toBe('knowledge-import-parameters')
  })

  it('保存问答提取参数并启动异步预览', async () => {
    const files = [{
      id: 11,
      fileOrder: 1,
      fileName: 'guide.md',
      contentType: 'text/markdown',
      contentSize: 12,
      validationStatus: 'VALID',
      previewStatus: 'PENDING',
      previewGeneration: 0,
      previewItemCount: 0,
      qaPairCount: 0,
      updatedAt: '2026-08-19T12:01:00Z',
    }]
    let currentBatch = batch({ files })
    fetchMock.mockImplementation(async (input, options) => {
      const path = String(input)
      if (path.endsWith('/model-providers')) {
        return response(200, [{
          models: [
            { id: 21, name: '通用对话', capability: 'CHAT', status: 'ENABLED' },
            { id: 22, name: '向量模型', capability: 'EMBEDDING', status: 'ENABLED' },
          ],
        }])
      }
      if (path === '/api/admin/v1/operations/external-services?serviceType=MINERU') {
        return response(200, [{
          id: 31,
          name: 'MinerU 主配置',
          serviceType: 'MINERU',
          providerCode: 'GENERIC_HTTP',
          baseUrl: 'https://mineru.example.com',
          credentialMasked: 'tok***ret',
          configSchemaVersion: 1,
          config: { parsePath: '/parse' },
          status: 'ENABLED',
          testStatus: 'SUCCEEDED',
        }])
      }
      if (path.endsWith('/parameters') && options?.method === 'PUT') {
        currentBatch = batch({
          files,
          status: 'CONFIGURED',
          processingMode: 'QA',
          chunkStrategy: 'DELIMITER',
          maxTokens: 800,
          overlapTokens: 80,
          delimiters: ['。', '\n\n'],
          qaModelConfigId: 21,
          parserType: 'MINERU',
          parserServiceConfigId: 31,
          parserFallbackPolicy: 'LOCAL',
          previewGeneration: 1,
        })
        return response(200, currentBatch)
      }
      if (path.endsWith('/preview') && options?.method === 'POST') {
        currentBatch = batch({
          ...currentBatch,
          status: 'PREVIEWING',
        })
        return response(200, currentBatch)
      }
      return response(200, currentBatch)
    })
    const router = createWizardRouter()
    await router.push('/knowledge/7/datasets/import/1/parameters')
    const wrapper = mount(TestRoot, { global: { plugins: [router] } })
    await flushPromises()

    await wrapper.get('[data-testid="processing-mode-qa"]').setValue(true)
    await wrapper.get('[data-testid="chunk-strategy-delimiter"]').setValue(true)
    await wrapper.get('input[name="maxTokens"]').setValue(800)
    await wrapper.get('input[name="overlapTokens"]').setValue(80)
    await wrapper.get('textarea[name="delimiterText"]').setValue('。|\n\n')
    await wrapper.get('select[name="qaModelConfigId"]').setValue('21')
    await wrapper.get('[data-testid="parser-type-mineru"]').setValue(true)
    await wrapper.get('select[name="parserServiceConfigId"]').setValue('31')
    await wrapper.get('select[name="parserFallbackPolicy"]').setValue('LOCAL')
    await wrapper.get('[data-testid="parameters-next-button"]').trigger('click')
    await flushPromises()

    const parameterCall = fetchMock.mock.calls.find(([path, options]) =>
      String(path).endsWith('/parameters') && options?.method === 'PUT',
    )
    expect(JSON.parse(String(parameterCall?.[1]?.body))).toEqual({
      processingMode: 'QA',
      chunkStrategy: 'DELIMITER',
      maxTokens: 800,
      overlapTokens: 80,
      delimiterText: '。|\n\n',
      qaModelConfigId: 21,
      parserType: 'MINERU',
      parserServiceConfigId: 31,
      parserFallbackPolicy: 'LOCAL',
    })
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/knowledge-import-batches/1/preview',
      expect.objectContaining({ method: 'POST' }),
    )
    expect(router.currentRoute.value.name).toBe('knowledge-import-preview')
  })

  it('恢复预览、展示来源并使用稳定幂等键确认一次', async () => {
    const readyBatch = batch({
      status: 'READY',
      processingMode: 'QA',
      chunkStrategy: 'PARAGRAPH',
      parserType: 'MINERU',
      parserServiceConfigId: 31,
      parserFallbackPolicy: 'LOCAL',
      previewGeneration: 2,
      files: [{
        id: 11,
        fileOrder: 1,
        fileName: 'guide.pdf',
        contentType: 'application/pdf',
        contentSize: 128,
        validationStatus: 'VALID',
        previewStatus: 'SUCCEEDED',
        previewGeneration: 2,
        previewItemCount: 1,
        qaPairCount: 1,
        updatedAt: '2026-08-19T12:02:00Z',
      }],
    })
    fetchMock.mockImplementation(async (input, options) => {
      const path = String(input)
      if (path.includes('/preview') && options?.method !== 'POST') {
        return response(200, {
          items: [{
            id: 31,
            fileId: 11,
            itemType: 'QA',
            itemNumber: 1,
            sourceChunkNumber: 3,
            headingPath: '安装 > Docker',
            pageNumber: 6,
            tokenCount: 42,
            question: '如何启动？',
            answer: '使用 Docker Compose 启动。',
            sourceExcerpt: '进入项目目录后执行启动命令。',
            validationStatus: 'VALID',
          }],
          total: 1,
          page: 1,
          size: 20,
          generation: 2,
          batchStatus: 'READY',
        })
      }
      if (path.endsWith('/confirm') && options?.method === 'POST') {
        return response(200, {
          batchId: 1,
          knowledgeBaseId: 7,
          status: 'CONFIRMED',
          targetIndexVersion: 4,
          documentIds: [51],
          confirmedAt: '2026-08-19T12:03:00Z',
        })
      }
      return response(200, readyBatch)
    })
    const router = createWizardRouter()
    await router.push('/knowledge/7/datasets/import/1/preview')
    const wrapper = mount(TestRoot, { global: { plugins: [router] } })
    await flushPromises()

    expect(wrapper.text()).toContain('如何启动？')
    expect(wrapper.text()).toContain('使用 Docker Compose 启动。')
    expect(wrapper.text()).toContain('第 6 页')
    expect(wrapper.text()).toContain('分片 3')
    expect(wrapper.text()).toContain('MinerU')
    expect(wrapper.text()).toContain('失败时回退本地解析')

    await wrapper.get('[data-testid="preview-next-button"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.name).toBe('knowledge-import-confirm')
    expect(wrapper.text()).toContain('MinerU')
    expect(wrapper.text()).toContain('失败时回退本地解析')

    const confirmButton = wrapper.get('[data-testid="confirm-import-button"]')
    await Promise.all([confirmButton.trigger('click'), confirmButton.trigger('click')])
    await flushPromises()

    const confirmCalls = fetchMock.mock.calls.filter(([path, options]) =>
      String(path).endsWith('/confirm') && options?.method === 'POST',
    )
    expect(confirmCalls).toHaveLength(1)
    expect(new Headers(confirmCalls[0]?.[1]?.headers).get('Idempotency-Key'))
      .toBe('11111111-1111-4111-8111-111111111111')
    expect(router.currentRoute.value.name).toBe('knowledge-datasets')
  })

  it('明确放弃批次后返回数据集页面', async () => {
    fetchMock.mockImplementation(async (input, options) => {
      if (String(input).endsWith('/knowledge-import-batches/1')
        && options?.method === 'DELETE') {
        return response(204)
      }
      return response(200, batch())
    })
    const router = createWizardRouter()
    await router.push('/knowledge/7/datasets/import/1/files')
    const wrapper = mount(TestRoot, { global: { plugins: [router] } })
    await flushPromises()

    await wrapper.get('[data-testid="abandon-import-button"]').trigger('click')
    await flushPromises()

    expect(confirm).toHaveBeenCalledWith('放弃本次导入？暂存文件和预览数据将被删除。')
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/knowledge-import-batches/1',
      expect.objectContaining({ method: 'DELETE' }),
    )
    expect(router.currentRoute.value.name).toBe('knowledge-datasets')
  })

  it('刷新不可访问步骤时恢复到批次最近可用步骤', async () => {
    const configuredBatch = batch({
      status: 'CONFIGURED',
      previewGeneration: 1,
      files: [{
        id: 11,
        fileOrder: 1,
        fileName: 'guide.md',
        contentType: 'text/markdown',
        contentSize: 12,
        validationStatus: 'VALID',
        previewStatus: 'PENDING',
        previewGeneration: 0,
        previewItemCount: 0,
        qaPairCount: 0,
        updatedAt: '2026-08-19T12:01:00Z',
      }],
    })
    fetchMock.mockResolvedValue(response(200, configuredBatch))
    const router = createWizardRouter()
    await router.push('/knowledge/7/datasets/import/1/confirm')
    mount(TestRoot, { global: { plugins: [router] } })
    await flushPromises()

    expect(router.currentRoute.value.name).toBe('knowledge-import-preview')
    expect(router.currentRoute.value.fullPath)
      .toBe('/knowledge/7/datasets/import/1/preview')
  })

  it('预览失败时在对应文件展示安全错误摘要', async () => {
    const failedBatch = batch({
      status: 'PREVIEW_FAILED',
      previewGeneration: 2,
      errorSummary: '部分文件预览失败',
      files: [{
        id: 11,
        fileOrder: 1,
        fileName: 'broken.pdf',
        contentType: 'application/pdf',
        contentSize: 128,
        validationStatus: 'VALID',
        previewStatus: 'FAILED',
        previewGeneration: 2,
        previewItemCount: 0,
        qaPairCount: 0,
        errorSummary: 'PDF 文件无法解析',
        updatedAt: '2026-08-19T12:02:00Z',
      }],
    })
    fetchMock.mockImplementation(async input => {
      if (String(input).includes('/preview')) {
        return response(200, {
          items: [],
          total: 0,
          page: 1,
          size: 20,
          generation: 2,
          batchStatus: 'PREVIEW_FAILED',
        })
      }
      return response(200, failedBatch)
    })
    const router = createWizardRouter()
    await router.push('/knowledge/7/datasets/import/1/preview')
    const wrapper = mount(TestRoot, { global: { plugins: [router] } })
    await flushPromises()

    const failedFile = wrapper.get('[data-testid="preview-file-11"]')
    expect(failedFile.text()).toContain('预览失败')
    expect(failedFile.text()).toContain('PDF 文件无法解析')
  })
})
