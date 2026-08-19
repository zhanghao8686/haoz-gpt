import type { InjectionKey, Ref } from 'vue'

export type KnowledgeBaseStatus = 'ACTIVE' | 'ARCHIVED'
export type EmbeddingRebuildStatus = 'IDLE' | 'PENDING' | 'RUNNING' | 'FAILED'

export interface KnowledgeBase {
  id: number
  name: string
  description?: string
  embeddingModelConfigId: number
  status: KnowledgeBaseStatus
  activeIndexVersion?: number
  pendingEmbeddingModelConfigId?: number
  embeddingRebuildStatus: EmbeddingRebuildStatus
  embeddingRebuildErrorSummary?: string
}

export interface KnowledgeContext {
  knowledge: Ref<KnowledgeBase | undefined>
  refreshKnowledge: () => Promise<void>
  replaceKnowledge: (knowledge: KnowledgeBase) => void
}

export const knowledgeContextKey: InjectionKey<KnowledgeContext> = Symbol('knowledge-context')
