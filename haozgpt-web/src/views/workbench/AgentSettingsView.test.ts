import { createPinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, provide, ref } from 'vue'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import { agentContextKey, type AgentDraft } from './agentContext'
import AgentSettingsView from './AgentSettingsView.vue'

const fetchMock = vi.fn<typeof fetch>()

/**
 * 创建 JSON Fetch 响应。
 *
 * @param body JSON 响应
 * @return Fetch 响应
 */
function response(body: unknown): Response {
  return {
    ok: true,
    status: 200,
    headers: { get: () => 'application/json' },
    json: async () => body,
  } as unknown as Response
}

describe('Agent 基础配置页面', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    vi.stubGlobal('confirm', vi.fn(() => false))
    fetchMock.mockImplementation(async input => {
      const path = String(input)
      if (path.endsWith('/model-providers')) {
        return response([{
          models: [{ id: 11, name: '对话模型', capability: 'CHAT', status: 'ENABLED' }],
        }])
      }
      if (path.endsWith('/knowledge-bases') || path.endsWith('/tools') || path.endsWith('/skills')) {
        return response([])
      }
      return response({ toolIds: [], skillIds: [] })
    })
  })

  it('存在未保存修改时阻止离开页面', async () => {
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
          { path: 'settings', component: AgentSettingsView },
          { path: 'other', component: { template: '<div>其他页面</div>' } },
        ],
      }],
    })
    await router.push('/agent/settings')
    const wrapper = mount({ template: '<RouterView />' }, {
      global: { plugins: [createPinia(), router] },
    })
    await flushPromises()
    await wrapper.get('input[name="configAgentName"]').setValue('客服助手 2')
    await router.push('/agent/other')

    expect(confirm).toHaveBeenCalledWith('基础配置还有未保存修改，确定离开当前页面吗？')
    expect(router.currentRoute.value.fullPath).toBe('/agent/settings')
  })
})
