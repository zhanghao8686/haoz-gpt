import type { InjectionKey, Ref } from 'vue'

export interface AgentDraft {
  id: number
  name: string
  description?: string
  status: 'DRAFT'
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
