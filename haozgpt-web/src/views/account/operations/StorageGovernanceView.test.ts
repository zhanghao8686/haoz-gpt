import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import StorageGovernanceView from './StorageGovernanceView.vue'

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

describe('存储治理页面', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
  })

  it('创建一致性扫描并刷新扫描事实', async () => {
    let scanCreated = false
    fetchMock.mockImplementation(async (input, init) => {
      const path = String(input)
      if (path.startsWith('/api/admin/v1/operations/storage-scans?')) {
        return response(page(scanCreated
          ? [{
              id: 11,
              operationTaskId: 21,
              scanType: 'CONSISTENCY',
              storageType: 'MINIO',
              bucket: 'haozgpt',
              objectPrefix: 'documents/',
              objectCount: 8,
              totalSize: 2048,
              referenceCount: 7,
              missingCount: 1,
              orphanCount: 2,
              createdAt: '2026-08-22T01:00:00Z',
            }]
          : []))
      }
      if (
        path === '/api/admin/v1/operations/storage-scans'
        && init?.method === 'POST'
      ) {
        scanCreated = true
        return response({
          id: 11,
          operationTaskId: 21,
          scanType: 'CONSISTENCY',
          bucket: 'haozgpt',
          objectPrefix: 'documents/',
          objectCount: 0,
          totalSize: 0,
          referenceCount: 0,
          missingCount: 0,
          orphanCount: 0,
          createdAt: '2026-08-22T01:00:00Z',
        }, 201)
      }
      throw new Error(`未配置测试接口：${init?.method ?? 'GET'} ${path}`)
    })

    const wrapper = mount(StorageGovernanceView)
    await flushPromises()

    expect(wrapper.text()).toContain('暂无扫描记录')
    await wrapper.get('select[name="scanType"]').setValue('CONSISTENCY')
    await wrapper.get('input[name="objectPrefix"]').setValue('documents/')
    await wrapper.get('[data-testid="create-storage-scan"]').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/operations/storage-scans',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({
          scanType: 'CONSISTENCY',
          bucket: null,
          objectPrefix: 'documents/',
        }),
      }),
    )
    expect(wrapper.text()).toContain('一致性扫描')
    expect(wrapper.text()).toContain('缺失 1')
    expect(wrapper.text()).toContain('孤儿 2')
  })

  it('为开放孤儿申请清理，并为待审批申请设置保留期', async () => {
    let activeView: 'issues' | 'cleanups' = 'issues'
    fetchMock.mockImplementation(async (input, init) => {
      const path = String(input)
      if (path.startsWith('/api/admin/v1/operations/storage-scans?')) {
        return response(page([]))
      }
      if (path.startsWith('/api/admin/v1/operations/storage-issues?')) {
        activeView = 'issues'
        return response(page([{
          id: 41,
          scanId: 11,
          issueType: 'ORPHAN',
          storageType: 'MINIO',
          bucket: 'haozgpt',
          objectKey: 'documents/orphan.pdf',
          objectSize: 1024,
          status: 'OPEN',
          createdAt: '2026-08-22T01:00:00Z',
          updatedAt: '2026-08-22T01:00:00Z',
        }]))
      }
      if (
        path === '/api/admin/v1/operations/storage-issues/41/cleanups'
        && init?.method === 'POST'
      ) {
        return response({
          id: 31,
          storageIssueId: 41,
          status: 'PENDING',
          requestReason: '确认无业务引用',
          requestedByUserId: 7,
          issueType: 'ORPHAN',
          bucket: 'haozgpt',
          objectKey: 'documents/orphan.pdf',
          objectSize: 1024,
          createdAt: '2026-08-22T01:00:00Z',
          updatedAt: '2026-08-22T01:00:00Z',
        }, 201)
      }
      if (path.startsWith('/api/admin/v1/operations/storage-cleanups?')) {
        activeView = 'cleanups'
        return response(page([{
          id: 31,
          storageIssueId: 41,
          status: 'PENDING',
          requestReason: '确认无业务引用',
          requestedByUserId: 7,
          issueType: 'ORPHAN',
          bucket: 'haozgpt',
          objectKey: 'documents/orphan.pdf',
          objectSize: 1024,
          createdAt: '2026-08-22T01:00:00Z',
          updatedAt: '2026-08-22T01:00:00Z',
        }]))
      }
      if (
        path === '/api/admin/v1/operations/storage-cleanups/31/approve'
        && init?.method === 'POST'
      ) {
        return response({
          id: 31,
          status: 'WAITING_RETENTION',
        })
      }
      throw new Error(`未配置测试接口：${init?.method ?? 'GET'} ${path}`)
    })

    const wrapper = mount(StorageGovernanceView)
    await flushPromises()
    await wrapper.get('[data-testid="storage-tab-issues"]').trigger('click')
    await flushPromises()

    expect(activeView).toBe('issues')
    expect(wrapper.text()).toContain('documents/orphan.pdf')
    await wrapper.get('[data-testid="request-storage-cleanup"]').trigger('click')
    await wrapper.get('textarea[name="requestReason"]').setValue('确认无业务引用')
    await wrapper.get('[data-testid="submit-storage-cleanup"]').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/operations/storage-issues/41/cleanups',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({ requestReason: '确认无业务引用' }),
      }),
    )

    await wrapper.get('[data-testid="storage-tab-cleanups"]').trigger('click')
    await flushPromises()
    expect(activeView).toBe('cleanups')
    await wrapper.get('[data-testid="approve-storage-cleanup"]').trigger('click')
    await wrapper.get('input[name="retentionDays"]').setValue(7)
    await wrapper.get('textarea[name="decisionNote"]').setValue('批准，保留期后执行')
    await wrapper.get('[data-testid="submit-cleanup-decision"]').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/operations/storage-cleanups/31/approve',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({
          approved: true,
          decisionNote: '批准，保留期后执行',
          retentionDays: 7,
        }),
      }),
    )
  })
})
