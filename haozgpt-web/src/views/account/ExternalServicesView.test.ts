import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ExternalServicesView from './ExternalServicesView.vue'

const fetchMock = vi.fn<typeof fetch>()

/**
 * 创建 JSON Fetch 响应。
 *
 * @param body JSON 响应
 * @param status HTTP 状态码
 * @return Fetch 响应
 */
function response(body: unknown, status = 200): Response {
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: { get: () => 'application/json' },
    json: async () => body,
  } as unknown as Response
}

/**
 * 创建一份脱敏的 MinerU 配置。
 *
 * @param overrides 覆盖字段
 * @return 外部服务配置
 */
function configuration(overrides: Record<string, unknown> = {}) {
  return {
    id: 1,
    name: 'MinerU 主配置',
    serviceType: 'MINERU',
    providerCode: 'GENERIC_HTTP',
    baseUrl: 'https://mineru.example.com',
    credentialMasked: 'tok***ret',
    configSchemaVersion: 1,
    config: {
      parsePath: '/parse',
      testPath: '/health',
      requestTimeoutMs: 5000,
      maxResponseBytes: 1048576,
      maxFileBytes: 10485760,
      allowedContentTypes: ['application/pdf'],
    },
    status: 'ENABLED',
    testStatus: 'SUCCEEDED',
    lastTestedAt: '2026-08-21T08:00:00Z',
    createdAt: '2026-08-21T07:00:00Z',
    updatedAt: '2026-08-21T08:00:00Z',
    ...overrides,
  }
}

describe('外部服务配置页面', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    vi.stubGlobal('confirm', vi.fn(() => true))
  })

  it('只展示脱敏凭证，并支持自检、编辑和带影响确认的停用', async () => {
    let current = configuration()
    fetchMock.mockImplementation(async (input, init) => {
      const path = String(input)
      const method = init?.method ?? 'GET'
      if (path === '/api/admin/v1/operations/external-services' && method === 'GET') {
        return response([current])
      }
      if (path === '/api/admin/v1/operations/external-services/1/test' && method === 'POST') {
        return response({
          success: true,
          capabilities: ['document.parse'],
          providerVersion: 'contract-v1',
          testedAt: '2026-08-21T09:00:00Z',
        })
      }
      if (path === '/api/admin/v1/operations/external-services/1' && method === 'PUT') {
        const payload = JSON.parse(String(init?.body))
        current = configuration({
          ...payload,
          credentialMasked: 'tok***ret',
        })
        return response(current)
      }
      if (path === '/api/admin/v1/operations/external-services/1/impact' && method === 'GET') {
        return response({
          importBatchCount: 2,
          documentCount: 3,
          attachmentCount: 0,
        })
      }
      if (path === '/api/admin/v1/operations/external-services/1/status' && method === 'PUT') {
        current = configuration({ status: 'DISABLED' })
        return response({
          configuration: current,
          impact: {
            importBatchCount: 2,
            documentCount: 3,
            attachmentCount: 0,
          },
        })
      }
      throw new Error(`未配置测试接口：${method} ${path}`)
    })

    const wrapper = mount(ExternalServicesView)
    await flushPromises()

    expect(wrapper.text()).toContain('MinerU 主配置')
    expect(wrapper.text()).toContain('tok***ret')
    expect(wrapper.text()).not.toContain('token-secret')

    await wrapper.get('[data-testid="test-external-service-1"]').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('document.parse')
    expect(wrapper.text()).toContain('contract-v1')

    await wrapper.get('[data-testid="edit-external-service-1"]').trigger('click')
    const credentialInput = wrapper.get('input[name="externalServiceCredential"]')
    expect((credentialInput.element as HTMLInputElement).value).toBe('')
    expect(credentialInput.attributes('placeholder')).toContain('tok***ret')
    await wrapper.get('input[name="externalServiceBaseUrl"]')
      .setValue('https://mineru-new.example.com')
    await wrapper.get('[data-testid="external-service-form"]').trigger('submit')
    await flushPromises()

    const updateCall = fetchMock.mock.calls.find(([path, init]) =>
      String(path) === '/api/admin/v1/operations/external-services/1' && init?.method === 'PUT')
    expect(JSON.parse(String(updateCall?.[1]?.body))).toMatchObject({
      baseUrl: 'https://mineru-new.example.com',
      credential: null,
      configSchemaVersion: 1,
    })

    await wrapper.get('[data-testid="toggle-external-service-1"]').trigger('click')
    await flushPromises()

    expect(confirm).toHaveBeenCalledWith(
      '停用后会影响 2 个导入批次、3 份文档和 0 个语音附件。确认停用？',
    )
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/operations/external-services/1/status',
      expect.objectContaining({
        method: 'PUT',
        body: JSON.stringify({ status: 'DISABLED' }),
      }),
    )
  })

  it('创建 ASR 配置时提交版本化安全限制和真实凭证', async () => {
    fetchMock.mockImplementation(async (input, init) => {
      const path = String(input)
      const method = init?.method ?? 'GET'
      if (path === '/api/admin/v1/operations/external-services' && method === 'GET') {
        return response([])
      }
      if (path === '/api/admin/v1/operations/external-services' && method === 'POST') {
        return response(configuration({
          id: 2,
          name: 'ASR 主配置',
          serviceType: 'ASR',
          credentialMasked: 'asr***ret',
          status: 'DISABLED',
          testStatus: 'UNTESTED',
        }), 201)
      }
      throw new Error(`未配置测试接口：${method} ${path}`)
    })
    const wrapper = mount(ExternalServicesView)
    await flushPromises()

    await wrapper.get('[data-testid="create-external-service"]').trigger('click')
    await wrapper.get('input[name="externalServiceName"]').setValue('ASR 主配置')
    await wrapper.get('select[name="externalServiceType"]').setValue('ASR')
    await wrapper.get('input[name="externalServiceBaseUrl"]')
      .setValue('https://speech.example.com')
    await wrapper.get('input[name="externalServiceCredential"]').setValue('asr-secret')
    await wrapper.get('input[name="externalServicePath"]').setValue('/recognize')
    await wrapper.get('[data-testid="external-service-form"]').trigger('submit')
    await flushPromises()

    const createCall = fetchMock.mock.calls.find(([path, init]) =>
      String(path) === '/api/admin/v1/operations/external-services' && init?.method === 'POST')
    expect(JSON.parse(String(createCall?.[1]?.body))).toMatchObject({
      name: 'ASR 主配置',
      serviceType: 'ASR',
      providerCode: 'GENERIC_HTTP',
      baseUrl: 'https://speech.example.com',
      credential: 'asr-secret',
      configSchemaVersion: 1,
      status: 'DISABLED',
      config: expect.objectContaining({
        recognizePath: '/recognize',
        requestTimeoutMs: 10000,
        maxResponseBytes: 1048576,
        maxFileBytes: 10485760,
      }),
    })
  })
})
