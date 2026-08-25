import type { InjectionKey, Ref } from 'vue'

export type KnowledgeImportStatus =
  | 'DRAFT'
  | 'CONFIGURED'
  | 'PREVIEWING'
  | 'READY'
  | 'PREVIEW_FAILED'
  | 'CONFIRMED'
  | 'ABANDONED'
  | 'EXPIRED'

export type KnowledgeImportMode = 'CHUNK' | 'QA'
export type KnowledgeChunkStrategy = 'PARAGRAPH' | 'LENGTH' | 'DELIMITER'
export type KnowledgeParserType = 'LOCAL' | 'MINERU'
export type KnowledgeParserFallbackPolicy = 'FAIL' | 'LOCAL'

export interface KnowledgeImportFile {
  id: number
  fileOrder: number
  fileName: string
  contentType: string
  contentSize: number
  contentHash?: string
  validationStatus: 'PENDING' | 'VALID' | 'INVALID'
  previewStatus: 'PENDING' | 'PROCESSING' | 'SUCCEEDED' | 'FAILED'
  previewGeneration: number
  previewItemCount: number
  qaPairCount: number
  errorSummary?: string
  updatedAt: string
}

export interface KnowledgeImportBatch {
  id: number
  knowledgeBaseId: number
  status: KnowledgeImportStatus
  processingMode: KnowledgeImportMode
  chunkStrategy: KnowledgeChunkStrategy
  maxTokens: number
  overlapTokens: number
  delimiters: string[]
  qaModelConfigId?: number
  parserType: KnowledgeParserType
  parserServiceConfigId?: number
  parserFallbackPolicy: KnowledgeParserFallbackPolicy
  previewGeneration: number
  errorSummary?: string
  expiresAt: string
  createdAt: string
  updatedAt: string
  files: KnowledgeImportFile[]
}

export interface KnowledgePreviewItem {
  id: number
  fileId: number
  itemType: 'CHUNK' | 'QA'
  itemNumber: number
  sourceChunkNumber: number
  headingPath?: string
  pageNumber?: number
  tokenCount?: number
  content?: string
  question?: string
  answer?: string
  sourceExcerpt?: string
  validationStatus: 'VALID' | 'EMPTY_QA' | 'FAILED'
  errorSummary?: string
}

export interface KnowledgePreviewPage {
  items: KnowledgePreviewItem[]
  total: number
  page: number
  size: number
  generation: number
  batchStatus: KnowledgeImportStatus
}

export interface KnowledgeImportContext {
  batch: Ref<KnowledgeImportBatch | undefined>
  isLoading: Ref<boolean>
  pageError: Ref<string>
  replaceBatch: (batch: KnowledgeImportBatch) => void
  reloadBatch: () => Promise<KnowledgeImportBatch | undefined>
  allowRouteLeave: () => void
}

export const knowledgeImportContextKey: InjectionKey<KnowledgeImportContext> =
  Symbol('knowledge-import-context')
