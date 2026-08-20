import { createPinia } from 'pinia'
import { mount } from '@vue/test-utils'
import { defineComponent, provide, ref } from 'vue'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import { useWorkflowStore } from '../../stores/workflow'
import { agentContextKey, type AgentDraft } from './agentContext'
import AgentWorkflowView from './AgentWorkflowView.vue'

describe('Agent 工作流页面', () => {
  beforeEach(() => {
    vi.stubGlobal('confirm', vi.fn(() => false))
  })

  it('工作流草稿未保存时阻止离开页面', async () => {
    const agent = ref<AgentDraft>({
      id: 7,
      name: '客服助手',
      status: 'DRAFT',
      agentType: 'WORKFLOW',
      modelConfigId: 11,
      systemPrompt: '可靠回答',
      draftVersion: 4,
      knowledgeBaseIds: [],
    })
    const Host = defineComponent({
      setup() {
        provide(agentContextKey, {
          agent,
          refreshAgent: vi.fn(),
        })
      },
      template: '<RouterView />',
    })
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{
        path: '/agent',
        component: Host,
        children: [
          { path: 'workflow', component: AgentWorkflowView },
          { path: 'other', component: { template: '<div>其他页面</div>' } },
        ],
      }],
    })
    const pinia = createPinia()
    await router.push('/agent/workflow')
    mount({ template: '<RouterView />' }, {
      global: {
        plugins: [pinia, router],
        stubs: {
          WorkflowWorkbench: { template: '<div>工作流画布</div>' },
        },
      },
    })
    const workflowStore = useWorkflowStore(pinia)
    workflowStore.updateNodeConfig('llm-1', { temperature: 0.7 })
    await router.push('/agent/other')

    expect(confirm).toHaveBeenCalledWith('工作流还有未保存修改，确定离开当前页面吗？')
    expect(router.currentRoute.value.fullPath).toBe('/agent/workflow')
  })

  it('只把当前 Agent 交给独立工作流画布', async () => {
    const agent = ref<AgentDraft>({
      id: 7,
      name: '客服助手',
      status: 'DRAFT',
      agentType: 'WORKFLOW',
      modelConfigId: 11,
      systemPrompt: '可靠回答',
      draftVersion: 4,
      knowledgeBaseIds: [3],
    })
    const WorkflowWorkbenchStub = defineComponent({
      name: 'WorkflowWorkbench',
      props: {
        agent: {
          type: Object,
          required: true,
        },
      },
      template: '<div data-testid="workflow-agent">{{ agent.name }}</div>',
    })
    const Host = defineComponent({
      setup() {
        provide(agentContextKey, {
          agent,
          refreshAgent: vi.fn(),
        })
      },
      template: '<RouterView />',
    })
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{
        path: '/agent',
        component: Host,
        children: [{ path: 'workflow', component: AgentWorkflowView }],
      }],
    })
    await router.push('/agent/workflow')
    const wrapper = mount({ template: '<RouterView />' }, {
      global: {
        plugins: [createPinia(), router],
        stubs: {
          WorkflowWorkbench: WorkflowWorkbenchStub,
        },
      },
    })

    expect(wrapper.get('[data-testid="workflow-agent"]').text()).toBe('客服助手')
  })

  it('将调试页返回的节点和结构定位参数交给工作流画布', async () => {
    const agent = ref<AgentDraft>({
      id: 7,
      name: '客服助手',
      status: 'DRAFT',
      agentType: 'WORKFLOW',
      modelConfigId: 11,
      systemPrompt: '可靠回答',
      draftVersion: 4,
      knowledgeBaseIds: [],
    })
    const WorkflowWorkbenchStub = defineComponent({
      name: 'WorkflowWorkbench',
      props: {
        agent: { type: Object, required: true },
        focusNodeId: { type: String, default: '' },
        workflowIssue: { type: String, default: '' },
      },
      template: `
        <div data-testid="workflow-focus">
          {{ focusNodeId }}:{{ workflowIssue }}
        </div>
      `,
    })
    const Host = defineComponent({
      setup() {
        provide(agentContextKey, {
          agent,
          refreshAgent: vi.fn(),
        })
      },
      template: '<RouterView />',
    })
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{
        path: '/agent',
        component: Host,
        children: [{ path: 'workflow', component: AgentWorkflowView }],
      }],
    })
    await router.push('/agent/workflow?focusNode=llm&workflowIssue=workflow-invalid')
    const wrapper = mount({ template: '<RouterView />' }, {
      global: {
        plugins: [createPinia(), router],
        stubs: {
          WorkflowWorkbench: WorkflowWorkbenchStub,
        },
      },
    })

    expect(wrapper.get('[data-testid="workflow-focus"]').text())
      .toContain('llm:workflow-invalid')
  })
})
