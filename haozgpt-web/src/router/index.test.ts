import { createPinia } from 'pinia'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory } from 'vue-router'
import { createAppRouter, installAuthenticationGuard, loginRedirect } from './index'

const fetchMock = vi.fn<typeof fetch>()

/**
 * 创建会话检查使用的最小 JSON 响应。
 *
 * @param status HTTP 状态码
 * @param body JSON 响应体
 * @return Fetch 响应
 */
function jsonResponse(status: number, body: unknown): Response {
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

describe('平台路由', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    Object.defineProperty(window, 'scrollTo', {
      configurable: true,
      value: vi.fn(),
    })
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('将根地址重定向到门户，并为四区子路由标记正确区域', async () => {
    const router = createAppRouter(createMemoryHistory())

    await router.push('/')
    await router.isReady()
    expect(router.currentRoute.value.fullPath).toBe('/portal')
    expect(router.currentRoute.value.meta.area).toBe('portal')

    await router.push('/workbench/agents/7/workflow')
    expect(router.currentRoute.value.meta.area).toBe('workbench')

    await router.push('/workbench/agents/7/conversation')
    expect(router.currentRoute.value.name).toBe('agent-conversation')
    expect(router.currentRoute.value.meta.area).toBe('workbench')

    await router.push('/knowledge/8/search')
    expect(router.currentRoute.value.meta.area).toBe('knowledge')

    await router.push('/knowledge/8/datasets/import/21/preview')
    expect(router.currentRoute.value.name).toBe('knowledge-import-preview')
    expect(router.currentRoute.value.meta.area).toBe('knowledge')

    await router.push('/account/models')
    expect(router.currentRoute.value.meta.area).toBe('account')

    await router.push('/account/open-platform?tab=logs')
    expect(router.currentRoute.value.name).toBe('account-open-platform')
    expect(router.currentRoute.value.meta.area).toBe('account')

    await router.push('/account/operations/external-services')
    expect(router.currentRoute.value.name).toBe('account-external-services')
    expect(router.currentRoute.value.meta.area).toBe('account')

    await router.push('/account/operations/tasks')
    expect(router.currentRoute.value.name).toBe('account-operations-tasks')
    expect(router.currentRoute.value.meta.area).toBe('account')

    await router.push('/account/operations/storage')
    expect(router.currentRoute.value.name).toBe('account-storage-governance')
    expect(router.currentRoute.value.meta.area).toBe('account')

    await router.push('/account/operations/archive')
    expect(router.currentRoute.value.name).toBe('account-archive-operations')
    expect(router.currentRoute.value.meta.area).toBe('account')

    await router.push('/workbench/agents/7/channels')
    expect(router.currentRoute.value.name).toBe('agent-channels')
    expect(router.currentRoute.value.meta.area).toBe('workbench')

    await router.push('/operations/analytics')
    expect(router.currentRoute.value.name).toBe('operations-analytics')
    expect(router.currentRoute.value.meta.area).toBe('operations')

    await router.push('/operations/quality/feedback')
    expect(router.currentRoute.value.name).toBe('operations-quality-feedback')
    expect(router.currentRoute.value.meta.area).toBe('operations')

    await router.push('/operations/customer-service')
    expect(router.currentRoute.value.name).toBe('operations-customer-service')
    expect(router.currentRoute.value.meta.area).toBe('operations')
  })

  it('未登录访问受保护资源时跳转登录并保留完整原地址', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse(401, {
      type: 'unauthenticated',
      title: '未认证',
      status: 401,
    }))
    const router = createAppRouter(createMemoryHistory())
    installAuthenticationGuard(router, createPinia())

    await router.push('/knowledge/12/search?mode=HYBRID')
    await router.isReady()

    expect(router.currentRoute.value.name).toBe('login')
    expect(router.currentRoute.value.query.redirect)
      .toBe('/knowledge/12/search?mode=HYBRID')
  })

  it('公开聊天不检查管理员会话，非法资源参数保持原地址进入未找到页面', async () => {
    const router = createAppRouter(createMemoryHistory())
    installAuthenticationGuard(router, createPinia())

    await router.push('/chat/9')
    await router.isReady()
    expect(router.currentRoute.value.name).toBe('public-chat')
    expect(fetchMock).not.toHaveBeenCalled()

    await router.push('/c/web-key')
    expect(router.currentRoute.value.name).toBe('public-channel-chat')

    await router.push('/embed/embed-key')
    expect(router.currentRoute.value.name).toBe('public-embed-chat')
    expect(fetchMock).not.toHaveBeenCalled()

    await router.push('/workbench/agents/0/workflow')
    expect(router.currentRoute.value.name).toBe('not-found')
    expect(router.currentRoute.value.fullPath).toBe('/workbench/agents/0/workflow')

    await router.push('/knowledge/8/datasets/import/0/files')
    expect(router.currentRoute.value.name).toBe('not-found')
    expect(router.currentRoute.value.fullPath).toBe('/knowledge/8/datasets/import/0/files')

    for (const invalidId of ['1e2', '0x10', '1.0', '9007199254740992']) {
      await router.push(`/chat/${invalidId}`)
      expect(router.currentRoute.value.name).toBe('not-found')
      expect(router.currentRoute.value.fullPath).toBe(`/chat/${invalidId}`)
    }
  })

  it('已登录用户可以直接恢复受保护资源地址', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse(200, {
      authenticated: true,
      user: {
        id: 1,
        username: 'admin',
      },
    }))
    const router = createAppRouter(createMemoryHistory())
    installAuthenticationGuard(router, createPinia())

    await router.push('/workbench/agents/3/publish')
    await router.isReady()

    expect(router.currentRoute.value.fullPath).toBe('/workbench/agents/3/publish')
    expect(router.currentRoute.value.meta.requiresAuth).toBe(true)
  })

  it('登录回跳只接受站内受保护地址', () => {
    const router = createAppRouter(createMemoryHistory())

    expect(loginRedirect(router, '/knowledge/12/search?mode=HYBRID'))
      .toBe('/knowledge/12/search?mode=HYBRID')
    expect(loginRedirect(router, 'https://outside.example.com'))
      .toBe('/portal')
    expect(loginRedirect(router, '//outside.example.com'))
      .toBe('/portal')
    expect(loginRedirect(router, '/chat/9'))
      .toBe('/portal')
    expect(loginRedirect(router, '/missing-page'))
      .toBe('/portal')
  })
})
