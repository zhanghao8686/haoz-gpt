import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import OperationsTasksView from './OperationsTasksView.vue'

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

describe('运行任务总览页面', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    vi.stubGlobal('confirm', vi.fn(() => true))
  })

  it('展示统计和详情，只为可取消任务提供确认操作并在取消后刷新', async () => {
    let overviewRequests = 0
    fetchMock.mockImplementation(async (input, init) => {
      const path = String(input)
      if (path.startsWith('/api/admin/v1/operations/overview?')) {
        overviewRequests += 1
        return response({
          counts: {
            queued: 1,
            running: 1,
            failed: 1,
            cancelled: 0,
            completed: 1,
          },
          health: {
            modelFailureCount: 2,
            flywayStatus: 'READY',
            flywayVersion: '15',
            storage: {
              status: 'AVAILABLE',
              usedBytes: 2048,
              totalBytes: null,
            },
          },
          tasks: {
            page: 1,
            size: 20,
            total: 2,
            totalPages: 1,
            items: [
              {
                type: 'AGENT_RUN',
                id: 11,
                state: 'RUNNING',
                sourceStatus: 'RUNNING',
                stage: 'MODEL_STREAM',
                progressCurrent: 2,
                progressTotal: 10,
                createdAt: '2026-08-21T08:00:00Z',
                startedAt: '2026-08-21T08:00:01Z',
                updatedAt: '2026-08-21T08:00:02Z',
                cancellable: true,
              },
              {
                type: 'WEBHOOK_DELIVERY',
                id: 12,
                state: 'RUNNING',
                sourceStatus: 'RUNNING',
                stage: 'DELIVERING',
                createdAt: '2026-08-21T07:00:00Z',
                updatedAt: '2026-08-21T07:00:01Z',
                cancellable: false,
              },
            ],
          },
        })
      }
      if (
        path === '/api/admin/v1/operations/tasks/AGENT_RUN/11/cancel'
        && init?.method === 'POST'
      ) {
        return response({
          type: 'AGENT_RUN',
          id: 11,
          idempotent: false,
        })
      }
      throw new Error(`未配置测试接口：${init?.method ?? 'GET'} ${path}`)
    })

    const wrapper = mount(OperationsTasksView)
    await flushPromises()

    expect(wrapper.text()).toContain('排队 1')
    expect(wrapper.text()).toContain('运行 1')
    expect(wrapper.text()).toContain('失败 1')
    expect(wrapper.text()).toContain('Flyway 正常 · V15')
    expect(wrapper.text()).toContain('已用 2 KB')
    expect(wrapper.text()).toContain('MODEL_STREAM')
    expect(wrapper.text()).toContain('2 / 10')
    expect(wrapper.findAll('[data-testid="cancel-operation-task"]')).toHaveLength(1)

    await wrapper.get('[data-testid="cancel-operation-task"]').trigger('click')
    await flushPromises()

    expect(window.confirm).toHaveBeenCalledWith(
      '确认取消 AGENT_RUN #11？该操作会通知当前执行器停止任务。',
    )
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/operations/tasks/AGENT_RUN/11/cancel',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({ reason: '管理员从运行总览取消任务' }),
      }),
    )
    expect(overviewRequests).toBe(2)
  })

  it('支持类型筛选并在用户拒绝确认时不发起取消', async () => {
    vi.mocked(window.confirm).mockReturnValue(false)
    fetchMock.mockResolvedValue(response({
      counts: {
        queued: 0,
        running: 1,
        failed: 0,
        cancelled: 0,
        completed: 0,
      },
      health: {
        modelFailureCount: 0,
        flywayStatus: 'READY',
        flywayVersion: '15',
        storage: { status: 'UNAVAILABLE' },
      },
      tasks: {
        page: 1,
        size: 20,
        total: 1,
        totalPages: 1,
        items: [{
          type: 'KNOWLEDGE_JOB',
          id: 21,
          state: 'RUNNING',
          sourceStatus: 'RUNNING',
          createdAt: '2026-08-21T08:00:00Z',
          updatedAt: '2026-08-21T08:00:00Z',
          cancellable: true,
        }],
      },
    }))
    const wrapper = mount(OperationsTasksView)
    await flushPromises()

    await wrapper.get('select[name="taskType"]').setValue('KNOWLEDGE_JOB')
    await flushPromises()
    expect(fetchMock.mock.calls.some(([input]) =>
      String(input).includes('type=KNOWLEDGE_JOB'))).toBe(true)

    const requestCount = fetchMock.mock.calls.length
    await wrapper.get('[data-testid="cancel-operation-task"]').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledTimes(requestCount)
  })

  it('支持状态筛选和分页并把页码重置规则传给后端', async () => {
    fetchMock.mockResolvedValue(response({
      counts: {
        queued: 0,
        running: 1,
        failed: 0,
        cancelled: 0,
        completed: 0,
      },
      health: {
        modelFailureCount: 0,
        flywayStatus: 'READY',
        flywayVersion: '15',
        storage: { status: 'UNAVAILABLE' },
      },
      tasks: {
        page: 1,
        size: 20,
        total: 21,
        totalPages: 2,
        items: [],
      },
    }))
    const wrapper = mount(OperationsTasksView)
    await flushPromises()

    await wrapper.get('select[name="taskState"]').setValue('RUNNING')
    await flushPromises()
    expect(fetchMock.mock.calls.some(([input]) => {
      const path = String(input)
      return path.includes('state=RUNNING') && path.includes('page=1')
    })).toBe(true)

    await wrapper.get('[data-testid="next-operation-task-page"]').trigger('click')
    await flushPromises()
    expect(fetchMock.mock.calls.some(([input]) =>
      String(input).includes('page=2'))).toBe(true)

    await wrapper.get('input[name="from"]').setValue('2026-08-21T08:00')
    await wrapper.get('input[name="to"]').setValue('2026-08-21T18:00')
    await flushPromises()
    expect(fetchMock.mock.calls.some(([input]) => {
      const url = new URL(String(input), 'http://localhost')
      return url.searchParams.get('from')
          === new Date('2026-08-21T08:00').toISOString()
        && url.searchParams.get('to')
          === new Date('2026-08-21T18:00').toISOString()
    })).toBe(true)
  })
})
