import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import QualityOperationsView from './QualityOperationsView.vue'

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

describe('质量运营页面', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    vi.stubGlobal('confirm', vi.fn(() => true))
  })

  it('处理反馈并保留优化状态', async () => {
    let updatedPayload: Record<string, unknown> | undefined
    fetchMock.mockImplementation(async (input, init) => {
      const path = String(input)
      const method = init?.method ?? 'GET'
      if (path.startsWith('/api/admin/v1/quality/feedback?')) {
        return response({
          items: [{
            id: 91,
            messageId: 81,
            conversationId: 71,
            agentId: 7,
            channelId: 31,
            subjectKeyHash: 'a'.repeat(64),
            feedbackType: 'DISLIKE',
            category: 'INACCURATE',
            content: '发薪日期不准确',
            handlingStatus: 'PENDING',
            handlingNote: null,
            optimizationStatus: 'PENDING',
            optimizationNote: null,
            handledByUserId: null,
            handledAt: null,
            createdAt: '2026-08-20T08:00:00Z',
            updatedAt: '2026-08-20T08:00:00Z',
          }],
          total: 1,
        })
      }
      if (path === '/api/admin/v1/quality/feedback' && method === 'PUT') {
        updatedPayload = JSON.parse(String(init?.body)) as Record<string, unknown>
        return response({
          id: 91,
          messageId: 81,
          conversationId: 71,
          agentId: 7,
          channelId: 31,
          subjectKeyHash: 'a'.repeat(64),
          feedbackType: 'DISLIKE',
          category: 'INACCURATE',
          content: '发薪日期不准确',
          handledByUserId: 1,
          handledAt: '2026-08-21T08:00:00Z',
          createdAt: '2026-08-20T08:00:00Z',
          updatedAt: '2026-08-21T08:00:00Z',
          ...updatedPayload,
        })
      }
      throw new Error(`未配置测试接口：${method} ${path}`)
    })

    const wrapper = mount(QualityOperationsView, {
      props: { section: 'feedback' },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('发薪日期不准确')
    expect(wrapper.text()).toContain('待处理')

    await wrapper.get('[data-testid="handle-feedback-91"]').trigger('click')
    await wrapper.get('select[name="feedbackHandlingStatus"]').setValue('RESOLVED')
    await wrapper.get('textarea[name="feedbackHandlingNote"]').setValue('已核对制度原文')
    await wrapper.get('select[name="feedbackOptimizationStatus"]').setValue('IN_PROGRESS')
    await wrapper.get('textarea[name="feedbackOptimizationNote"]').setValue('补充发薪日样本')
    await wrapper.get('[data-testid="feedback-handling-form"]').trigger('submit')
    await flushPromises()

    expect(updatedPayload).toEqual({
      id: 91,
      handlingStatus: 'RESOLVED',
      handlingNote: '已核对制度原文',
      optimizationStatus: 'IN_PROGRESS',
      optimizationNote: '补充发薪日样本',
    })
    expect(wrapper.text()).toContain('已处理')
    expect(wrapper.text()).toContain('优化中')
  })

  it('维护样本、启动评测并取消运行', async () => {
    let samplePayload: Record<string, unknown> | undefined
    let evaluationPayload: Record<string, unknown> | undefined
    fetchMock.mockImplementation(async (input, init) => {
      const path = String(input)
      const method = init?.method ?? 'GET'
      if (path === '/api/admin/v1/quality/evaluation-datasets') {
        return response([{
          id: 41,
          name: '制度问答基线',
          description: '核心制度问题',
          currentVersion: 2,
          status: 'ACTIVE',
          createdByUserId: 1,
          createdAt: '2026-08-20T08:00:00Z',
          updatedAt: '2026-08-20T08:00:00Z',
        }])
      }
      if (path === '/api/admin/v1/quality/evaluation-datasets/41/samples'
        && method === 'GET') {
        return response([{
          id: 51,
          datasetId: 41,
          question: '每月几号发薪？',
          expectedAnswer: '每月十号',
          knowledgeScope: {},
          tags: ['薪酬'],
          sourceFeedbackId: null,
          enabled: true,
          createdAt: '2026-08-20T08:00:00Z',
          updatedAt: '2026-08-20T08:00:00Z',
        }])
      }
      if (path === '/api/admin/v1/quality/evaluation-datasets/41/samples'
        && method === 'POST') {
        samplePayload = JSON.parse(String(init?.body)) as Record<string, unknown>
        return response({
          id: 52,
          datasetId: 41,
          sourceFeedbackId: null,
          createdAt: '2026-08-21T08:00:00Z',
          updatedAt: '2026-08-21T08:00:00Z',
          ...samplePayload,
        }, 201)
      }
      if (path === '/api/admin/v1/quality/evaluation-runs' && method === 'POST') {
        evaluationPayload = JSON.parse(String(init?.body)) as Record<string, unknown>
        return response({
          id: 61,
          datasetId: 41,
          datasetVersion: 3,
          agentId: 7,
          publicationId: 17,
          publicationVersion: 4,
          evaluationType: 'RULE',
          evaluatorModelConfigId: null,
          evaluationConfig: {},
          status: 'PENDING',
          totalCount: 2,
          completedCount: 0,
          failedCount: 0,
          aggregateScore: null,
          attemptCount: 0,
          cancelRequestedAt: null,
          createdByUserId: 1,
          startedAt: null,
          completedAt: null,
          errorSummary: null,
          createdAt: '2026-08-21T08:00:00Z',
          updatedAt: '2026-08-21T08:00:00Z',
        }, 201)
      }
      if (path === '/api/admin/v1/quality/evaluation-runs/61/cancel'
        && method === 'POST') {
        return response({
          id: 61,
          status: 'CANCELLED',
          totalCount: 2,
          completedCount: 0,
          failedCount: 0,
        })
      }
      throw new Error(`未配置测试接口：${method} ${path}`)
    })

    const wrapper = mount(QualityOperationsView, {
      props: { section: 'datasets' },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('制度问答基线')
    expect(wrapper.text()).toContain('每月几号发薪？')

    await wrapper.get('[data-testid="create-evaluation-sample"]').trigger('click')
    await wrapper.get('textarea[name="sampleQuestion"]').setValue('年假如何计算？')
    await wrapper.get('textarea[name="sampleExpectedAnswer"]').setValue('按司龄计算')
    await wrapper.get('input[name="sampleTags"]').setValue('休假,制度')
    await wrapper.get('[data-testid="evaluation-sample-form"]').trigger('submit')
    await flushPromises()

    expect(samplePayload).toEqual({
      question: '年假如何计算？',
      expectedAnswer: '按司龄计算',
      knowledgeScope: {},
      tags: ['休假', '制度'],
      sourceFeedbackId: null,
      enabled: true,
    })

    await wrapper.setProps({ section: 'evaluations' })
    await flushPromises()
    await wrapper.get('select[name="evaluationDatasetId"]').setValue('41')
    await wrapper.get('input[name="evaluationAgentId"]').setValue('7')
    await wrapper.get('input[name="evaluationPublicationVersion"]').setValue('4')
    await wrapper.get('select[name="evaluationType"]').setValue('RULE')
    await wrapper.get('[data-testid="evaluation-run-form"]').trigger('submit')
    await flushPromises()

    expect(evaluationPayload).toEqual({
      datasetId: 41,
      agentId: 7,
      publicationVersion: 4,
      evaluationType: 'RULE',
      evaluatorModelConfigId: null,
      evaluationConfig: {},
    })
    expect(wrapper.text()).toContain('0 / 2')

    await wrapper.get('[data-testid="cancel-evaluation-61"]').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('已取消')
  })

  it('更新质量任务并记录复测验收', async () => {
    let updatePayload: Record<string, unknown> | undefined
    fetchMock.mockImplementation(async (input, init) => {
      const path = String(input)
      const method = init?.method ?? 'GET'
      if (path.startsWith('/api/admin/v1/quality/tasks?')) {
        return response({
          items: [{
            id: 71,
            title: '修正发薪日回答',
            agentId: 7,
            knowledgeBaseId: 21,
            sourceType: 'FEEDBACK',
            sourceId: 91,
            rootCause: '样本不足',
            handlingSuggestion: '补充制度样本',
            baselineScore: 0.4,
            retestScore: null,
            retestEvaluationResultId: null,
            assigneeUserId: 1,
            priority: 'HIGH',
            dueDate: '2026-08-30',
            status: 'WAITING_RETEST',
            acceptanceRecord: null,
            createdByUserId: 1,
            completedAt: null,
            createdAt: '2026-08-20T08:00:00Z',
            updatedAt: '2026-08-20T08:00:00Z',
          }],
          total: 1,
        })
      }
      if (path === '/api/admin/v1/quality/tasks/71' && method === 'PUT') {
        updatePayload = JSON.parse(String(init?.body)) as Record<string, unknown>
        return response({
          id: 71,
          agentId: 7,
          sourceType: 'FEEDBACK',
          sourceId: 91,
          createdByUserId: 1,
          createdAt: '2026-08-20T08:00:00Z',
          updatedAt: '2026-08-21T08:00:00Z',
          ...updatePayload,
        })
      }
      throw new Error(`未配置测试接口：${method} ${path}`)
    })

    const wrapper = mount(QualityOperationsView, {
      props: { section: 'tasks' },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('修正发薪日回答')
    await wrapper.get('[data-testid="edit-quality-task-71"]').trigger('click')
    await wrapper.get('input[name="qualityRetestScore"]').setValue('0.92')
    await wrapper.get('input[name="qualityRetestResultId"]').setValue('101')
    await wrapper.get('select[name="qualityTaskStatus"]').setValue('COMPLETED')
    await wrapper.get('textarea[name="qualityAcceptanceRecord"]').setValue('复测通过')
    await wrapper.get('[data-testid="quality-task-form"]').trigger('submit')
    await flushPromises()

    expect(updatePayload).toMatchObject({
      title: '修正发薪日回答',
      baselineScore: 0.4,
      retestScore: 0.92,
      retestEvaluationResultId: 101,
      status: 'COMPLETED',
      acceptanceRecord: '复测通过',
    })
    expect(wrapper.text()).toContain('已完成')
    expect(wrapper.text()).toContain('复测通过')
  })

  it('访问反馈和质量任务后续分页', async () => {
    fetchMock.mockImplementation(async (input) => {
      const path = String(input)
      if (path.includes('/quality/feedback?page=')) {
        const secondPage = path.includes('page=2')
        return response({
          items: [{
            id: secondPage ? 92 : 91,
            messageId: secondPage ? 82 : 81,
            conversationId: 71,
            agentId: 7,
            channelId: 31,
            feedbackType: 'DISLIKE',
            category: 'INACCURATE',
            content: secondPage ? '第二页反馈' : '第一页反馈',
            handlingStatus: 'PENDING',
            handlingNote: null,
            optimizationStatus: 'PENDING',
            optimizationNote: null,
            handledByUserId: null,
            handledAt: null,
            createdAt: '2026-08-20T08:00:00Z',
            updatedAt: '2026-08-20T08:00:00Z',
          }],
          total: 21,
        })
      }
      if (path.includes('/quality/tasks?page=')) {
        const secondPage = path.includes('page=2')
        return response({
          items: [{
            id: secondPage ? 72 : 71,
            title: secondPage ? '第二页质量任务' : '第一页质量任务',
            agentId: 7,
            knowledgeBaseId: 21,
            sourceType: 'FEEDBACK',
            sourceId: 91,
            rootCause: null,
            handlingSuggestion: null,
            baselineScore: null,
            retestScore: null,
            retestEvaluationResultId: null,
            assigneeUserId: null,
            priority: 'MEDIUM',
            dueDate: null,
            status: 'PENDING',
            acceptanceRecord: null,
          }],
          total: 21,
        })
      }
      throw new Error(`未配置测试接口：GET ${path}`)
    })

    const wrapper = mount(QualityOperationsView, {
      props: { section: 'feedback' },
    })
    await flushPromises()

    await wrapper.get('[data-testid="feedback-next"]').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('第二页反馈')

    await wrapper.setProps({ section: 'tasks' })
    await flushPromises()
    await wrapper.get('[data-testid="quality-tasks-next"]').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('第二页质量任务')
  })
})
