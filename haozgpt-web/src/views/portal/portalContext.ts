import type { InjectionKey } from 'vue'

export interface PortalContext {
  refreshConversations: () => Promise<void>
}

export const portalContextKey: InjectionKey<PortalContext> = Symbol('portal-context')
