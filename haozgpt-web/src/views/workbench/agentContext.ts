import type { InjectionKey, Ref } from 'vue'

export type AgentType = 'CONVERSATION' | 'WORKFLOW'

export interface AgentDraft {
  id: number
  name: string
  description?: string
  status: 'DRAFT'
  agentType: AgentType
  modelConfigId: number
  systemPrompt: string
  draftVersion: number
  knowledgeBaseIds: number[]
  updatedAt?: string
}

export interface AgentContext {
  agent: Ref<AgentDraft | undefined>
  refreshAgent: () => Promise<void>
}

export const agentContextKey: InjectionKey<AgentContext> = Symbol('agent-context')

/**
 * 返回 Agent 类型对应的默认编辑地址。
 *
 * @param agent Agent 类型和主键
 * @return 默认编辑地址
 */
export function agentEditorPath(
  agent: Pick<AgentDraft, 'id' | 'agentType'>,
): string {
  return agent.agentType === 'CONVERSATION'
    ? `/workbench/agents/${agent.id}/conversation`
    : `/workbench/agents/${agent.id}/settings`
}
