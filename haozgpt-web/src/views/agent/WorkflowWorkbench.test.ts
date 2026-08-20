import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { defineComponent } from 'vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { useWorkflowStore, type WorkflowDraft } from '../../stores/workflow'
import type { AgentDraft } from '../workbench/agentContext'
import WorkflowWorkbench from './WorkflowWorkbench.vue'

vi.mock('@vue-flow/core', async () => {
  const actual = await vi.importActual<typeof import('@vue-flow/core')>('@vue-flow/core')
  return {
    ...actual,
    VueFlow: defineComponent({
      name: 'VueFlow',
      template: '<div data-testid="workflow-canvas-stub" />',
    }),
    useVueFlow: () => ({
      screenToFlowCoordinate: (position: { x: number; y: number }) => position,
      zoomIn: vi.fn(),
      zoomOut: vi.fn(),
      fitView: vi.fn(),
    }),
  }
})

interface MockResponseBody {
  [key: string]: unknown
}

const fetchMock = vi.fn<typeof fetch>()
const customerAgent: AgentDraft = {
  id: 3,
  name: '客服助手',
  status: 'DRAFT',
  agentType: 'WORKFLOW',
  modelConfigId: 7,
  systemPrompt: '只根据可靠信息回答',
  draftVersion: 1,
  knowledgeBaseIds: [11],
}
const hrAgent: AgentDraft = {
  ...customerAgent,
  id: 9,
  name: '人事助手',
  modelConfigId: 17,
  knowledgeBaseIds: [],
}

/**
 * 创建供 API 客户端读取的最小 Fetch 响应。
 *
 * @param status HTTP 状态码
 * @param body JSON 响应体
 * @return 模拟响应
 */
function createResponse(
  status: number,
  body?: MockResponseBody | MockResponseBody[],
): Response {
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: {
      get: (name: string) => name.toLowerCase() === 'content-type'
        ? 'application/json'
        : null,
    },
    json: async () => body,
  } as Response
}

/**
 * 创建单节点工作流草稿。
 *
 * @param nodeId 节点标识
 * @param nodeType 节点类型
 * @param config 节点配置
 * @return 工作流草稿
 */
function createDraft(
  nodeId: string,
  nodeType: 'START' | 'KNOWLEDGE' | 'LLM' = 'START',
  config: Record<string, unknown> = {},
): WorkflowDraft {
  return {
    schemaVersion: 1,
    nodes: [{
      id: nodeId,
      type: nodeType,
      name: nodeId,
      position: { x: 120, y: 180 },
      config,
    }],
    edges: [],
  }
}

/**
 * 配置目录接口和指定 Agent 草稿的默认响应。
 *
 * @param workflow 工作流草稿
 * @param version 草稿版本
 */
function mockDefaultRequests(
  workflow: WorkflowDraft = createDraft('loaded-agent'),
  version = 1,
): void {
  fetchMock.mockImplementation(async (input) => {
    const path = String(input)
    if (path === '/api/admin/v1/model-providers') {
      return createResponse(200, [{
        id: 1,
        name: '主模型服务',
        models: [
          {
            id: 7,
            name: 'Qwen Chat',
            capability: 'CHAT',
            status: 'ENABLED',
          },
          {
            id: 17,
            name: '备用 Chat',
            capability: 'CHAT',
            status: 'ENABLED',
          },
        ],
      }])
    }
    if (path === '/api/admin/v1/knowledge-bases') {
      return createResponse(200, [{
        id: 11,
        name: '产品手册',
        status: 'ACTIVE',
      }])
    }
    if (path.endsWith('/workflow-draft')) {
      return createResponse(200, {
        version,
        schemaVersion: 1,
        workflow,
      })
    }
    throw new Error(`未模拟请求：${path}`)
  })
}

/**
 * 挂载指定 Agent 的独立工作流画布。
 *
 * @param agent 当前 Agent
 * @return 组件包装器
 */
function mountWorkbench(
  agent: AgentDraft = customerAgent,
  focusNodeId = '',
  workflowIssue = '',
) {
  const pinia = createPinia()
  setActivePinia(pinia)
  return mount(WorkflowWorkbench, {
    props: { agent, focusNodeId, workflowIssue },
    global: { plugins: [pinia] },
  })
}

/**
 * 等待挂载请求和界面更新完成。
 */
async function settleWorkbench(): Promise<void> {
  await flushPromises()
  await flushPromises()
}

describe('Agent 工作流画布', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('加载指定 Agent 草稿且不请求 Agent 列表', async () => {
    mockDefaultRequests(createDraft('agent-9-draft'), 4)

    const wrapper = mountWorkbench(hrAgent)
    await settleWorkbench()

    expect(useWorkflowStore().nodes.map(({ id }) => id)).toEqual(['agent-9-draft'])
    expect(wrapper.text()).toContain('人事助手')
    expect(wrapper.text()).toContain('草稿 v4')
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/agents/9/workflow-draft',
      expect.objectContaining({ credentials: 'include' }),
    )
    expect(fetchMock.mock.calls.some(([path]) => path === '/api/admin/v1/agents'))
      .toBe(false)
  })

  it('快速切换 Agent 时忽略已失效的旧草稿响应', async () => {
    let resolveHrWorkflow: ((response: Response) => void) | undefined
    let customerWorkflowCount = 0
    fetchMock.mockImplementation(async (input) => {
      const path = String(input)
      if (path === '/api/admin/v1/model-providers') {
        return createResponse(200, [{
          models: [{
            id: 7,
            name: 'Qwen Chat',
            capability: 'CHAT',
            status: 'ENABLED',
          }],
        }])
      }
      if (path === '/api/admin/v1/knowledge-bases') {
        return createResponse(200, [])
      }
      if (path === '/api/admin/v1/agents/3/workflow-draft') {
        customerWorkflowCount += 1
        return createResponse(200, {
          version: customerWorkflowCount,
          schemaVersion: 1,
          workflow: createDraft(
            customerWorkflowCount === 1 ? 'initial-customer' : 'current-customer',
          ),
        })
      }
      if (path === '/api/admin/v1/agents/9/workflow-draft') {
        return new Promise<Response>((resolve) => {
          resolveHrWorkflow = resolve
        })
      }
      throw new Error(`未模拟请求：${path}`)
    })
    const wrapper = mountWorkbench()
    await settleWorkbench()

    await wrapper.setProps({ agent: hrAgent })
    await flushPromises()
    await wrapper.setProps({ agent: customerAgent })
    await settleWorkbench()
    resolveHrWorkflow?.(createResponse(200, {
      version: 8,
      schemaVersion: 1,
      workflow: createDraft('stale-hr'),
    }))
    await settleWorkbench()

    expect(useWorkflowStore().nodes.map(({ id }) => id)).toEqual(['current-customer'])
    expect(wrapper.text()).toContain('客服助手')
  })

  it('组件卸载后忽略尚未完成的草稿响应', async () => {
    let resolveWorkflow: ((response: Response) => void) | undefined
    fetchMock.mockImplementation(async (input) => {
      const path = String(input)
      if (path === '/api/admin/v1/model-providers') {
        return createResponse(200, [])
      }
      if (path === '/api/admin/v1/knowledge-bases') {
        return createResponse(200, [])
      }
      if (path === '/api/admin/v1/agents/3/workflow-draft') {
        return new Promise<Response>((resolve) => {
          resolveWorkflow = resolve
        })
      }
      throw new Error(`未模拟请求：${path}`)
    })
    const wrapper = mountWorkbench()
    await flushPromises()

    wrapper.unmount()
    const workflow = useWorkflowStore()
    workflow.loadDraft(createDraft('current-page'))
    resolveWorkflow?.(createResponse(200, {
      version: 1,
      schemaVersion: 1,
      workflow: createDraft('unmounted-page'),
    }))
    await settleWorkbench()

    expect(workflow.nodes.map(({ id }) => id)).toEqual(['current-page'])
  })

  it('草稿不存在时为当前 Agent 创建 starter', async () => {
    fetchMock.mockImplementation(async (input) => {
      const path = String(input)
      if (path === '/api/admin/v1/model-providers') {
        return createResponse(200, [])
      }
      if (path === '/api/admin/v1/knowledge-bases') {
        return createResponse(200, [])
      }
      if (path === '/api/admin/v1/agents/9/workflow-draft') {
        return createResponse(404, { detail: '草稿不存在' })
      }
      throw new Error(`未模拟请求：${path}`)
    })

    const wrapper = mountWorkbench(hrAgent)
    await settleWorkbench()

    const workflow = useWorkflowStore()
    expect(workflow.nodes.map(({ id }) => id)).toEqual(['start', 'llm', 'end'])
    expect(workflow.nodes.find(({ id }) => id === 'llm')?.data.config.modelConfigId).toBe(17)
    expect(workflow.isDirty).toBe(true)
    expect(wrapper.text()).toContain('草稿 v0')
  })

  it('只渲染三栏工作区和移动端三面板入口', async () => {
    mockDefaultRequests()
    const wrapper = mountWorkbench()
    await settleWorkbench()

    expect(wrapper.get('.node-library').attributes('aria-label')).toBe('工作流节点库')
    expect(wrapper.get('.workflow-canvas').attributes('aria-label')).toBe('工作流画布')
    expect(wrapper.get('.node-inspector').attributes('aria-label')).toBe('节点配置')
    expect(wrapper.findAll('[data-testid^="mobile-workflow-panel-"]')).toHaveLength(3)
    expect(wrapper.find('.feature-rail').exists()).toBe(false)
    expect(wrapper.find('.debug-dock').exists()).toBe(false)
    expect(wrapper.find('[data-testid="create-agent-button"]').exists()).toBe(false)

    await wrapper.get('[data-testid="mobile-workflow-panel-library"]').trigger('click')
    expect(wrapper.get('.node-library').classes()).toContain('mobile-workflow-panel--active')
    await wrapper.get('[data-testid="mobile-workflow-panel-inspector"]').trigger('click')
    expect(wrapper.get('.node-inspector').classes()).toContain('mobile-workflow-panel--active')
  })

  it('从调试页返回后选中失败节点并打开节点配置', async () => {
    mockDefaultRequests(createDraft('llm', 'LLM', {
      modelConfigId: 7,
      prompt: '可靠回答',
      temperature: 0.3,
      stream: true,
    }))

    const wrapper = mountWorkbench(customerAgent, 'llm', 'workflow-invalid')
    await settleWorkbench()

    expect(useWorkflowStore().selectedNodeId).toBe('llm')
    expect(wrapper.get('.node-inspector').text()).toContain('llm')
    expect(wrapper.get('.node-inspector').classes()).toContain('mobile-workflow-panel--active')
    expect(wrapper.get('[data-testid="workflow-issue"]').text()).toContain('工作流校验失败')
  })

  it('新增大模型节点时默认使用首个可用聊天模型', async () => {
    mockDefaultRequests(createDraft('start'))
    const wrapper = mountWorkbench()
    await settleWorkbench()

    const addLlmNodeButton = wrapper.findAll('.node-library-item')
      .find(button => button.text().includes('大模型对话'))
    expect(addLlmNodeButton).toBeDefined()
    await addLlmNodeButton!.trigger('click')

    const selectedNode = useWorkflowStore().selectedNode
    expect(selectedNode?.data.config.modelConfigId).toBe(7)
    expect(selectedNode?.data.config.model).toBe('Qwen Chat')
    expect(selectedNode?.position.x).toBeGreaterThan(0)
    expect(selectedNode?.position.y).toBeGreaterThan(0)
  })

  it('保存当前 Agent 工作流草稿并更新版本', async () => {
    const loadedDraft = createDraft('llm', 'LLM', {
      modelConfigId: 7,
      prompt: '可靠回答',
      temperature: 0.3,
      stream: true,
    })
    mockDefaultRequests(loadedDraft)
    const wrapper = mountWorkbench()
    await settleWorkbench()
    const workflow = useWorkflowStore()
    workflow.updateNodePosition('llm', { x: 512, y: 256 })
    await wrapper.vm.$nextTick()
    fetchMock.mockResolvedValueOnce(createResponse(201, {
      version: 2,
      schemaVersion: 1,
      workflow: workflow.toDraft(),
    }))

    await wrapper.get('[data-testid="save-workflow-button"]').trigger('click')
    await settleWorkbench()

    const [path, options] = fetchMock.mock.calls.at(-1) ?? []
    expect(path).toBe('/api/admin/v1/agents/3/workflow-drafts')
    expect(JSON.parse(String(options?.body))).toEqual({
      workflow: expect.objectContaining({
        schemaVersion: 1,
        nodes: [expect.objectContaining({
          id: 'llm',
          position: { x: 512, y: 256 },
        })],
      }),
    })
    expect(wrapper.text()).toContain('草稿 v2')
    expect(workflow.isDirty).toBe(false)
  })

  it('保存请求期间继续编辑时保留未保存状态', async () => {
    mockDefaultRequests()
    const wrapper = mountWorkbench()
    await settleWorkbench()
    const workflow = useWorkflowStore()
    workflow.addNode('llm', { x: 240, y: 140 })
    const savedDraft = workflow.toDraft()
    await wrapper.vm.$nextTick()
    let resolveSave: ((response: Response) => void) | undefined
    fetchMock.mockImplementationOnce(() => new Promise<Response>((resolve) => {
      resolveSave = resolve
    }))

    await wrapper.get('[data-testid="save-workflow-button"]').trigger('click')
    workflow.addNode('http', { x: 520, y: 280 })
    resolveSave?.(createResponse(201, {
      version: 2,
      schemaVersion: 1,
      workflow: savedDraft,
    }))
    await settleWorkbench()

    expect(workflow.isDirty).toBe(true)
  })

  it('可在知识检索节点开启问题优化并写入草稿状态', async () => {
    mockDefaultRequests(createDraft('knowledge', 'KNOWLEDGE', {
      knowledgeBaseIds: [11],
      retrievalMode: 'HYBRID',
      queryOptimization: false,
      citationTokenBudget: 3000,
    }))
    const wrapper = mountWorkbench()
    await settleWorkbench()
    const workflow = useWorkflowStore()
    workflow.selectNode('knowledge')
    await wrapper.vm.$nextTick()

    await wrapper.get('[data-testid="query-optimization-toggle"]').trigger('click')

    expect(workflow.toDraft().nodes[0]?.config).toMatchObject({
      queryOptimization: true,
    })
  })
})
