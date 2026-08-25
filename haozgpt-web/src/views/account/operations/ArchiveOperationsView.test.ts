import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ArchiveOperationsView from './ArchiveOperationsView.vue'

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
 * 创建统一分页响应。
 *
 * @param items 当前页记录
 * @return 分页响应
 */
function page<T>(items: T[]): {
  page: number
  size: number
  total: number
  totalPages: number
  items: T[]
} {
  return {
    page: 1,
    size: 20,
    total: items.length,
    totalPages: items.length ? 1 : 0,
    items,
  }
}

describe('归档与恢复页面', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    vi.spyOn(window, 'confirm').mockReturnValue(true)
  })

  it('创建手工策略，预览历史数据并批准执行', async () => {
    let policyCreated = false
    let batchCreated = false
    fetchMock.mockImplementation(async (input, init) => {
      const path = String(input)
      if (path === '/api/admin/v1/operations/archive-resource-types') {
        return response(['AGENT_RUN', 'AGENT_MESSAGE'])
      }
      if (path.startsWith('/api/admin/v1/operations/archive-policies?')) {
        return response(page(policyCreated
          ? [{
              id: 1,
              name: '运行归档',
              resourceType: 'AGENT_RUN',
              retentionDays: 30,
              executionMode: 'MANUAL',
              selectionConfig: { limit: 500 },
              storageType: 'MINIO',
              archiveBucket: 'haozgpt-archive',
              archivePrefix: 'agent-runs',
              enabled: true,
              createdAt: '2026-08-22T01:00:00Z',
              updatedAt: '2026-08-22T01:00:00Z',
            }]
          : []))
      }
      if (path.startsWith('/api/admin/v1/operations/archive-batches?')) {
        return response(page(batchCreated
          ? [{
              id: 11,
              policyId: 1,
              policyName: '运行归档',
              resourceType: 'AGENT_RUN',
              status: 'PREVIEWED',
              itemCount: 8,
              estimatedBytes: 2048,
              rangeStart: '2026-06-01T00:00:00Z',
              rangeEnd: '2026-07-01T00:00:00Z',
              createdAt: '2026-08-22T01:00:00Z',
            }]
          : []))
      }
      if (
        path === '/api/admin/v1/operations/archive-policies'
        && init?.method === 'POST'
      ) {
        policyCreated = true
        return response({
          id: 1,
          name: '运行归档',
          resourceType: 'AGENT_RUN',
          retentionDays: 30,
          executionMode: 'MANUAL',
          selectionConfig: { limit: 500 },
          storageType: 'MINIO',
          archiveBucket: 'haozgpt-archive',
          archivePrefix: 'agent-runs',
          enabled: true,
        }, 201)
      }
      if (
        path === '/api/admin/v1/operations/archive-policies/1/preview'
        && init?.method === 'POST'
      ) {
        batchCreated = true
        return response({
          id: 11,
          policyId: 1,
          status: 'PREVIEWED',
          itemCount: 8,
          estimatedBytes: 2048,
        }, 201)
      }
      if (
        path === '/api/admin/v1/operations/archive-batches/11/execute'
        && init?.method === 'POST'
      ) {
        return response({
          id: 11,
          policyId: 1,
          status: 'APPROVED',
          operationTaskId: 71,
        })
      }
      throw new Error(`未配置测试接口：${init?.method ?? 'GET'} ${path}`)
    })

    const wrapper = mount(ArchiveOperationsView)
    await flushPromises()

    expect(wrapper.text()).toContain('暂无归档策略')
    await wrapper.get('[data-testid="create-archive-policy"]').trigger('click')
    await wrapper.get('input[name="policyName"]').setValue('运行归档')
    await wrapper.get('select[name="resourceType"]').setValue('AGENT_RUN')
    await wrapper.get('input[name="retentionDays"]').setValue(30)
    await wrapper.get('input[name="archiveBucket"]').setValue('haozgpt-archive')
    await wrapper.get('input[name="archivePrefix"]').setValue('agent-runs')
    await wrapper.get('input[name="archiveLimit"]').setValue(500)
    await wrapper.get('[data-testid="archive-policy-form"]').trigger('submit')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/operations/archive-policies',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({
          name: '运行归档',
          resourceType: 'AGENT_RUN',
          retentionDays: 30,
          executionMode: 'MANUAL',
          scheduleCron: null,
          selectionConfig: { limit: 500 },
          storageType: 'MINIO',
          archiveBucket: 'haozgpt-archive',
          archivePrefix: 'agent-runs',
          enabled: true,
        }),
      }),
    )
    expect(wrapper.text()).toContain('运行归档')

    await wrapper.get('[data-testid="preview-archive-policy-1"]').trigger('click')
    await flushPromises()
    await wrapper.get('[data-testid="archive-tab-batches"]').trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('8 条')
    await wrapper.get('[data-testid="execute-archive-batch-11"]').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/operations/archive-batches/11/execute',
      expect.objectContaining({ method: 'POST' }),
    )
  })

  it('查看已归档清单并只恢复选中的资源', async () => {
    fetchMock.mockImplementation(async (input, init) => {
      const path = String(input)
      if (path === '/api/admin/v1/operations/archive-resource-types') {
        return response(['AGENT_RUN'])
      }
      if (path.startsWith('/api/admin/v1/operations/archive-policies?')) {
        return response(page([{
          id: 1,
          name: '运行归档',
          resourceType: 'AGENT_RUN',
          retentionDays: 30,
          executionMode: 'MANUAL',
          selectionConfig: { limit: 500 },
          storageType: 'MINIO',
          archiveBucket: 'haozgpt-archive',
          archivePrefix: 'agent-runs',
          enabled: true,
          createdAt: '2026-08-22T01:00:00Z',
          updatedAt: '2026-08-22T01:00:00Z',
        }]))
      }
      if (path.startsWith('/api/admin/v1/operations/archive-batches?')) {
        return response(page([{
          id: 11,
          policyId: 1,
          policyName: '运行归档',
          resourceType: 'AGENT_RUN',
          status: 'SUCCEEDED',
          itemCount: 2,
          estimatedBytes: 2048,
          manifestBucket: 'haozgpt-archive',
          manifestObjectKey: 'agent-runs/11/manifest.json',
          operationTaskId: 71,
          verifiedAt: '2026-08-22T01:10:00Z',
          completedAt: '2026-08-22T01:11:00Z',
          createdAt: '2026-08-22T01:00:00Z',
        }]))
      }
      if (path.startsWith('/api/admin/v1/operations/archive-batches/11/items?')) {
        return response(page([
          {
            id: 91,
            batchId: 11,
            resourceType: 'AGENT_RUN',
            resourceId: '501',
            restoreOrder: 10,
            archiveObjectKey: 'agent-runs/11/items/10-AGENT_RUN-501.json',
            payloadSize: 1024,
            restoreStatus: 'NOT_REQUESTED',
            createdAt: '2026-08-22T01:05:00Z',
          },
          {
            id: 92,
            batchId: 11,
            resourceType: 'AGENT_RUN',
            resourceId: '502',
            restoreOrder: 10,
            archiveObjectKey: 'agent-runs/11/items/10-AGENT_RUN-502.json',
            payloadSize: 1024,
            restoreStatus: 'SUCCEEDED',
            restoredAt: '2026-08-22T01:12:00Z',
            createdAt: '2026-08-22T01:05:00Z',
          },
        ]))
      }
      if (
        path === '/api/admin/v1/operations/archive-batches/11/restore'
        && init?.method === 'POST'
      ) {
        return response({
          id: 11,
          status: 'SUCCEEDED',
          operationTaskId: 72,
        })
      }
      throw new Error(`未配置测试接口：${init?.method ?? 'GET'} ${path}`)
    })

    const wrapper = mount(ArchiveOperationsView)
    await flushPromises()
    await wrapper.get('[data-testid="archive-tab-batches"]').trigger('click')
    await flushPromises()
    await wrapper.get('[data-testid="inspect-archive-batch-11"]').trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('资源 #501')
    await wrapper.get('input[value="501"]').setValue(true)
    await wrapper.get('[data-testid="restore-selected-archive-items"]').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/operations/archive-batches/11/restore',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({ resourceIds: ['501'] }),
      }),
    )
  })

  it('访问后续分页并从已验证的失败批次恢复', async () => {
    fetchMock.mockImplementation(async (input, init) => {
      const path = String(input)
      if (path === '/api/admin/v1/operations/archive-resource-types') {
        return response(['AGENT_RUN'])
      }
      if (path.includes('/archive-policies?page=1')) {
        return response({
          ...page([{
            id: 1,
            name: '第一页策略',
            resourceType: 'AGENT_RUN',
            retentionDays: 30,
            executionMode: 'MANUAL',
            selectionConfig: { limit: 500 },
            storageType: 'MINIO',
            archiveBucket: 'haozgpt-archive',
            archivePrefix: 'agent-runs',
            enabled: true,
            createdAt: '2026-08-22T01:00:00Z',
            updatedAt: '2026-08-22T01:00:00Z',
          }]),
          total: 21,
          totalPages: 2,
        })
      }
      if (path.includes('/archive-policies?page=2')) {
        return response({
          ...page([{
            id: 2,
            name: '第二页策略',
            resourceType: 'AGENT_RUN',
            retentionDays: 60,
            executionMode: 'MANUAL',
            selectionConfig: { limit: 500 },
            storageType: 'MINIO',
            archiveBucket: 'haozgpt-archive',
            archivePrefix: 'agent-runs',
            enabled: true,
            createdAt: '2026-08-22T01:00:00Z',
            updatedAt: '2026-08-22T01:00:00Z',
          }]),
          page: 2,
          total: 21,
          totalPages: 2,
        })
      }
      if (path.includes('/archive-batches?page=1')) {
        return response({
          ...page([]),
          total: 21,
          totalPages: 2,
        })
      }
      if (path.includes('/archive-batches?page=2')) {
        return response({
          ...page([{
            id: 12,
            policyId: 2,
            policyName: '第二页策略',
            resourceType: 'AGENT_RUN',
            status: 'FAILED',
            itemCount: 101,
            estimatedBytes: 4096,
            manifestBucket: 'haozgpt-archive',
            manifestObjectKey: 'agent-runs/12/manifest.json',
            verifiedAt: '2026-08-22T01:10:00Z',
            errorSummary: 'archive-export-attempts-exhausted',
            createdAt: '2026-08-22T01:00:00Z',
          }]),
          page: 2,
          total: 21,
          totalPages: 2,
        })
      }
      if (path.includes('/archive-batches/12/items?page=1')) {
        return response({
          ...page([{
            id: 91,
            batchId: 12,
            resourceType: 'AGENT_RUN',
            resourceId: '501',
            restoreOrder: 10,
            archiveObjectKey: 'agent-runs/12/items/10-AGENT_RUN-501.json',
            payloadSize: 1024,
            restoreStatus: 'NOT_REQUESTED',
            createdAt: '2026-08-22T01:05:00Z',
          }]),
          size: 100,
          total: 101,
          totalPages: 2,
        })
      }
      if (path.includes('/archive-batches/12/items?page=2')) {
        return response({
          ...page([{
            id: 92,
            batchId: 12,
            resourceType: 'AGENT_RUN',
            resourceId: '601',
            restoreOrder: 10,
            archiveObjectKey: 'agent-runs/12/items/10-AGENT_RUN-601.json',
            payloadSize: 1024,
            restoreStatus: 'NOT_REQUESTED',
            createdAt: '2026-08-22T01:05:00Z',
          }]),
          page: 2,
          size: 100,
          total: 101,
          totalPages: 2,
        })
      }
      if (
        path === '/api/admin/v1/operations/archive-batches/12/restore'
        && init?.method === 'POST'
      ) {
        return response({ id: 12, status: 'FAILED', operationTaskId: 73 })
      }
      throw new Error(`未配置测试接口：${init?.method ?? 'GET'} ${path}`)
    })

    const wrapper = mount(ArchiveOperationsView)
    await flushPromises()

    await wrapper.get('[data-testid="archive-policies-next"]').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('第二页策略')

    await wrapper.get('[data-testid="archive-tab-batches"]').trigger('click')
    await flushPromises()
    await wrapper.get('[data-testid="archive-batches-next"]').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('失败')

    await wrapper.get('[data-testid="inspect-archive-batch-12"]').trigger('click')
    await flushPromises()
    await wrapper.get('[data-testid="archive-items-next"]').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('资源 #601')

    await wrapper.get('input[value="601"]').setValue(true)
    await wrapper.get('[data-testid="restore-selected-archive-items"]').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/operations/archive-batches/12/restore',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({ resourceIds: ['601'] }),
      }),
    )
  })

  it('停用已启用的归档策略', async () => {
    let policyEnabled = true
    fetchMock.mockImplementation(async (input, init) => {
      const path = String(input)
      const policy = {
        id: 1,
        name: '运行归档',
        resourceType: 'AGENT_RUN',
        retentionDays: 30,
        executionMode: 'SCHEDULED',
        scheduleCron: '0 0 2 * * *',
        selectionConfig: { limit: 500 },
        storageType: 'MINIO',
        archiveBucket: 'haozgpt-archive',
        archivePrefix: 'agent-runs',
        enabled: policyEnabled,
        createdAt: '2026-08-22T01:00:00Z',
        updatedAt: '2026-08-22T01:00:00Z',
      }
      if (path === '/api/admin/v1/operations/archive-resource-types') {
        return response(['AGENT_RUN'])
      }
      if (path.startsWith('/api/admin/v1/operations/archive-policies?')) {
        return response(page([policy]))
      }
      if (path.startsWith('/api/admin/v1/operations/archive-batches?')) {
        return response(page([]))
      }
      if (
        path === '/api/admin/v1/operations/archive-policies/1/enabled'
        && init?.method === 'PUT'
      ) {
        policyEnabled = false
        return response({ ...policy, enabled: false })
      }
      throw new Error(`未配置测试接口：${init?.method ?? 'GET'} ${path}`)
    })

    const wrapper = mount(ArchiveOperationsView)
    await flushPromises()
    await wrapper.get('[data-testid="toggle-archive-policy-1"]').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/operations/archive-policies/1/enabled',
      expect.objectContaining({
        method: 'PUT',
        body: JSON.stringify({ enabled: false }),
      }),
    )
    expect(wrapper.text()).toContain('停用')
  })
})
