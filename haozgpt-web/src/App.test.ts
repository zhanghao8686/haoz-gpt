import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory } from 'vue-router'
import App from './App.vue'
import { apiRequest } from './api'
import { createAppRouter, installAuthenticationGuard } from './router'
import { useSessionStore } from './stores/session'

interface MockResponseBody {
  [key: string]: unknown
}

interface MockResponse {
  ok: boolean
  status: number
  statusText: string
  headers: {
    get: (name: string) => string | null
  }
  json: () => Promise<MockResponseBody | MockResponseBody[] | undefined>
}

const fetchMock = vi.fn<typeof fetch>()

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
): MockResponse {
  return {
    ok: status >= 200 && status < 300,
    status,
    statusText: status === 204 ? 'No Content' : 'Request failed',
    headers: {
      get: (name: string) => name.toLowerCase() === 'content-type'
        ? 'application/json'
        : null,
    },
    json: async () => body,
  }
}

/**
 * 将一个模拟响应加入 Fetch 调用队列。
 *
 * @param status HTTP 状态码
 * @param body JSON 响应体
 */
function queueResponse(
  status: number,
  body?: MockResponseBody | MockResponseBody[],
): void {
  fetchMock.mockResolvedValueOnce(createResponse(status, body) as Response)
}

/**
 * 挂载带独立 Pinia 的应用。
 *
 * @return 应用包装器
 */
async function mountApp(): Promise<VueWrapper> {
  const pinia = createPinia()
  const router = createAppRouter(createMemoryHistory())
  installAuthenticationGuard(router, pinia)
  await router.push(`${window.location.pathname}${window.location.search}`)

  return mount(App, {
    global: {
      plugins: [pinia, router],
    },
  })
}

/**
 * 等待应用挂载后的会话和页面请求完成。
 */
async function settleApplication(): Promise<void> {
  await flushPromises()
  await flushPromises()
}

/**
 * 完成管理员登录表单。
 *
 * @param wrapper 应用包装器
 * @param username 用户名
 * @param password 密码
 */
async function submitLogin(
  wrapper: VueWrapper,
  username = 'admin',
  password = 'secret-password',
): Promise<void> {
  await wrapper.get('input[name="username"]').setValue(username)
  await wrapper.get('input[name="password"]').setValue(password)
  await wrapper.get('form').trigger('submit')
  await settleApplication()
}

describe('管理员登录与模型配置闭环', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    vi.stubGlobal('scrollTo', vi.fn())
    window.history.replaceState({}, '', '/account/models')
  })

  afterEach(() => {
    window.history.replaceState({}, '', '/account/models')
    vi.unstubAllGlobals()
  })

  it('会话未认证时显示登录页，并携带 Cookie 查询会话', async () => {
    queueResponse(401, {
      type: 'unauthenticated',
      title: '未认证',
      status: 401,
      detail: '请先登录',
      requestId: 'request-1',
    })

    const wrapper = await mountApp()
    await settleApplication()

    expect(wrapper.get('h1').text()).toBe('登录 HaozGPT')
    expect(wrapper.get('input[name="password"]').attributes('type')).toBe('password')
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/auth/session',
      expect.objectContaining({ credentials: 'include' }),
    )
  })

  it('错误登录展示 Problem detail，并清空密码', async () => {
    queueResponse(401, {
      type: 'unauthenticated',
      title: '未认证',
      status: 401,
      detail: '请先登录',
    })
    queueResponse(401, {
      type: 'invalid-credentials',
      title: '登录失败',
      status: 401,
      detail: '用户名或密码错误',
      requestId: 'request-2',
    })

    const wrapper = await mountApp()
    await settleApplication()
    await submitLogin(wrapper)

    expect(wrapper.text()).toContain('用户名或密码错误')
    expect(wrapper.text()).toContain('request-2')
    expect(wrapper.get('input[name="password"]').element).toHaveProperty('value', '')
    expect(fetchMock).toHaveBeenLastCalledWith(
      '/api/admin/v1/auth/login',
      expect.objectContaining({
        credentials: 'include',
        method: 'POST',
        body: JSON.stringify({
          username: 'admin',
          password: 'secret-password',
        }),
      }),
    )
  })

  it('成功登录后进入模型配置工作区', async () => {
    queueResponse(401, {
      type: 'unauthenticated',
      title: '未认证',
      status: 401,
      detail: '请先登录',
    })
    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-1', username: 'admin' },
    })
    queueResponse(200, [])

    const wrapper = await mountApp()
    await settleApplication()
    await submitLogin(wrapper)

    expect(wrapper.get('h1').text()).toBe('模型配置')
    expect(wrapper.get('.admin-user').attributes('title')).toBe('admin')
    expect(wrapper.get('[data-testid="nav-workbench"]').attributes())
      .toMatchObject({
        'aria-label': '工作台',
        title: '工作台',
      })
  })

  it('认证后展示统一管理导航并可切换工作台', async () => {
    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-1', username: 'admin' },
    })
    queueResponse(200, [])

    const wrapper = await mountApp()
    await settleApplication()

    expect(wrapper.get('[data-testid="platform-shell"]').attributes('data-testid'))
      .toBe('platform-shell')
    expect(wrapper.get('[data-testid="nav-account"]').attributes('aria-current')).toBe('page')
    expect(wrapper.get('[data-testid="nav-knowledge"]').text()).toContain('知识库')
    expect(wrapper.find('[data-testid="nav-tools"]').exists()).toBe(false)

    queueResponse(200, [])
    await wrapper.get('[data-testid="nav-workbench"]').trigger('click')
    await settleApplication()

    expect(wrapper.get('h1').text()).toBe('工作台')
    expect(wrapper.vm.$route.fullPath).toBe('/workbench')
    expect(wrapper.get('[data-testid="nav-workbench"]').attributes('aria-current')).toBe('page')
  })

  it('切换平台模块后由 URL 恢复页面并重新加载业务状态', async () => {
    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-1', username: 'admin' },
    })
    queueResponse(200, [])

    const wrapper = await mountApp()
    await settleApplication()
    await wrapper.get('input[name="providerName"]').setValue('未保存供应商')

    queueResponse(200, [])
    await wrapper.get('[data-testid="nav-workbench"]').trigger('click')
    await settleApplication()
    expect(wrapper.get('h1').text()).toBe('工作台')

    queueResponse(200, [])
    await wrapper.vm.$router.push('/account/models')
    await settleApplication()

    expect(wrapper.get('input[name="providerName"]').element).toHaveProperty(
      'value',
      '',
    )
    expect(wrapper.vm.$route.fullPath).toBe('/account/models')
  })

  it('管理页面不再渲染重复的跨模块导航和退出入口', async () => {
    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-1', username: 'admin' },
    })
    queueResponse(200, [])

    const wrapper = await mountApp()
    await settleApplication()

    expect(wrapper.find('[aria-label="进入工作流"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="global-logout-button"]').exists()).toBe(false)
    expect(wrapper.findAll('[aria-label="退出登录"]')).toHaveLength(1)
    expect(wrapper.get('[data-testid="account-logout-button"]').attributes('title')).toBe('退出登录')
  })

  it('会话检查遇到服务异常时展示可重试错误，不伪装为未登录', async () => {
    fetchMock.mockRejectedValueOnce(new TypeError('network unavailable'))

    const wrapper = await mountApp()
    await settleApplication()

    expect(wrapper.text()).toContain('会话检查失败')
    expect(wrapper.text()).toContain('无法连接服务，请稍后重试')
    expect(wrapper.find('input[name="username"]').exists()).toBe(false)
    expect(wrapper.get('[data-testid="retry-session-button"]').text()).toContain('重试')
  })

  it('模型供应商加载失败时展示 Problem detail 和请求标识', async () => {
    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-1', username: 'admin' },
    })
    queueResponse(500, {
      type: 'model-provider-list-failed',
      title: '模型供应商查询失败',
      status: 500,
      detail: '暂时无法加载模型供应商',
      requestId: 'model-request-1',
    })

    const wrapper = await mountApp()
    await settleApplication()

    expect(wrapper.text()).toContain('暂时无法加载模型供应商')
    expect(wrapper.text()).toContain('model-request-1')
  })

  it('供应商查询只展示 API Key 已配置状态，不渲染响应中的明文', async () => {
    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-1', username: 'admin' },
    })
    queueResponse(200, [
      {
        id: 'provider-1',
        name: '主模型服务',
        providerType: 'OPENAI_COMPATIBLE',
        baseUrl: 'https://models.example.com/v1',
        apiKeyConfigured: true,
        apiKey: 'sk-plain-text-must-not-render',
        status: 'ENABLED',
        models: [],
      },
    ])

    const wrapper = await mountApp()
    await settleApplication()

    expect(wrapper.text()).toContain('API Key 已配置')
    expect(wrapper.text()).not.toContain('sk-plain-text-must-not-render')
    expect(wrapper.find('input[name="apiKey"]').element).toHaveProperty('value', '')
  })

  it('可以创建供应商，并使用受限供应商类型', async () => {
    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-1', username: 'admin' },
    })
    queueResponse(200, [])
    queueResponse(201, {
      id: 'provider-1',
      name: '百炼生产',
      providerType: 'BAILIAN',
      baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1',
      apiKeyConfigured: true,
      status: 'ENABLED',
      models: [],
    })

    const wrapper = await mountApp()
    await settleApplication()

    await wrapper.get('input[name="providerName"]').setValue('百炼生产')
    await wrapper.get('select[name="providerType"]').setValue('BAILIAN')
    await wrapper.get('input[name="baseUrl"]').setValue(
      'https://dashscope.aliyuncs.com/compatible-mode/v1',
    )
    await wrapper.get('input[name="apiKey"]').setValue('secret-key')
    await wrapper.get('[data-testid="provider-form"]').trigger('submit')
    await settleApplication()

    expect(wrapper.text()).toContain('百炼生产')
    expect(fetchMock).toHaveBeenLastCalledWith(
      '/api/admin/v1/model-providers',
      expect.objectContaining({
        credentials: 'include',
        method: 'POST',
        body: JSON.stringify({
          name: '百炼生产',
          providerType: 'BAILIAN',
          baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1',
          apiKey: 'secret-key',
        }),
      }),
    )
    expect(
      wrapper.get('select[name="providerType"]').findAll('option').map((option) => option.element.value),
    ).toEqual(['OPENAI_COMPATIBLE', 'BAILIAN'])
  })

  it('可以创建 Embedding 模型，并显示连接测试中的状态和维度结果', async () => {
    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-1', username: 'admin' },
    })
    queueResponse(200, [
      {
        id: 'provider-1',
        name: '主模型服务',
        providerType: 'OPENAI_COMPATIBLE',
        baseUrl: 'https://models.example.com/v1',
        apiKeyConfigured: true,
        status: 'ENABLED',
        models: [],
      },
    ])
    queueResponse(201, {
      id: 'model-1',
      name: '知识向量',
      capability: 'EMBEDDING',
      modelName: 'text-embedding-v3',
      embeddingDimension: 1024,
      status: 'ENABLED',
    })

    let resolveConnectionTest: ((value: Response) => void) | undefined
    fetchMock.mockImplementationOnce(() => new Promise((resolve) => {
      resolveConnectionTest = resolve
    }))

    const wrapper = await mountApp()
    await settleApplication()

    await wrapper.get('input[name="modelName"]').setValue('知识向量')
    await wrapper.get('select[name="capability"]').setValue('EMBEDDING')
    await wrapper.get('input[name="remoteModelName"]').setValue('text-embedding-v3')
    expect(wrapper.get('input[name="embeddingDimension"]').element).toHaveProperty('value', '1024')
    await wrapper.get('[data-testid="model-form"]').trigger('submit')
    await settleApplication()

    expect(wrapper.text()).toContain('知识向量')
    expect(fetchMock).toHaveBeenNthCalledWith(
      3,
      '/api/admin/v1/model-providers/provider-1/models',
      expect.objectContaining({
        credentials: 'include',
        method: 'POST',
        body: JSON.stringify({
          name: '知识向量',
          capability: 'EMBEDDING',
          modelName: 'text-embedding-v3',
          embeddingDimension: 1024,
          status: 'ENABLED',
        }),
      }),
    )

    await wrapper.get('[data-testid="test-model-model-1"]').trigger('click')
    expect(wrapper.text()).toContain('测试中')
    expect(wrapper.get('.test-state--testing').attributes()).toMatchObject({
      role: 'status',
      'aria-live': 'polite',
    })

    resolveConnectionTest?.(createResponse(200, {
      success: true,
      detail: '连接成功',
      actualEmbeddingDimension: 1024,
    }) as Response)
    await settleApplication()

    expect(wrapper.text()).toContain('连接成功 · 实际维度 1024')
  })

  it('退出后返回登录页', async () => {
    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-1', username: 'admin' },
    })
    queueResponse(200, [])
    queueResponse(204)

    const wrapper = await mountApp()
    await settleApplication()
    await wrapper.get('[data-testid="account-logout-button"]').trigger('click')
    await settleApplication()

    expect(wrapper.get('h1').text()).toBe('登录 HaozGPT')
    expect(fetchMock).toHaveBeenLastCalledWith(
      '/api/admin/v1/auth/logout',
      expect.objectContaining({
        credentials: 'include',
        method: 'POST',
      }),
    )
  })

  it('退出请求失败时保留当前会话并展示错误', async () => {
    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-1', username: 'admin' },
    })
    queueResponse(200, [])
    queueResponse(500, {
      type: 'logout-failed',
      title: '退出失败',
      status: 500,
      detail: '退出请求失败，请重试',
      requestId: 'logout-request-1',
    })

    const wrapper = await mountApp()
    await settleApplication()
    await wrapper.get('[data-testid="account-logout-button"]').trigger('click')
    await settleApplication()

    expect(wrapper.get('h1').text()).toBe('模型配置')
    expect(wrapper.text()).toContain('退出请求失败，请重试')
    expect(wrapper.text()).toContain('logout-request-1')
  })

  it('退出请求进行中时阻止重复提交', async () => {
    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-1', username: 'admin' },
    })
    queueResponse(200, [])
    let resolveLogout: ((value: Response) => void) | undefined
    fetchMock.mockImplementationOnce(() => new Promise((resolve) => {
      resolveLogout = resolve
    }))

    const wrapper = await mountApp()
    await settleApplication()
    const logoutButton = wrapper.get('[data-testid="account-logout-button"]')
    await logoutButton.trigger('click')
    await logoutButton.trigger('click')

    expect(logoutButton.attributes('disabled')).toBeDefined()
    expect(fetchMock.mock.calls.filter(([path]) =>
      String(path) === '/api/admin/v1/auth/logout')).toHaveLength(1)

    resolveLogout?.(createResponse(204) as Response)
    await settleApplication()
  })

  it('切换供应商时清空其他供应商的模型编辑状态', async () => {
    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-1', username: 'admin' },
    })
    queueResponse(200, [
      {
        id: 'provider-1',
        name: '供应商 A',
        providerType: 'OPENAI_COMPATIBLE',
        baseUrl: 'https://a.example.com/v1',
        apiKeyConfigured: true,
        status: 'ENABLED',
        models: [{
          id: 'model-1',
          name: '模型 A',
          capability: 'CHAT',
          modelName: 'model-a',
          status: 'ENABLED',
        }],
      },
      {
        id: 'provider-2',
        name: '供应商 B',
        providerType: 'BAILIAN',
        baseUrl: 'https://b.example.com/compatible-mode/v1',
        apiKeyConfigured: true,
        status: 'ENABLED',
        models: [],
      },
    ])

    const wrapper = await mountApp()
    await settleApplication()
    await wrapper.find('.row-actions button')?.trigger('click')
    expect(wrapper.get('input[name="modelName"]').element).toHaveProperty('value', '模型 A')
    expect(wrapper.get('[data-testid="model-form"]').text()).toContain('保存模型')

    await wrapper.findAll('.provider-item')[1]?.trigger('click')

    expect(wrapper.get('input[name="modelName"]').element).toHaveProperty('value', '')
    expect(wrapper.get('[data-testid="model-form"]').text()).toContain('创建模型')
  })

  it('保存模型期间切换供应商仍只更新原供应商', async () => {
    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-1', username: 'admin' },
    })
    queueResponse(200, [
      {
        id: 'provider-1',
        name: '供应商 A',
        providerType: 'OPENAI_COMPATIBLE',
        baseUrl: 'https://a.example.com/v1',
        apiKeyConfigured: true,
        status: 'ENABLED',
        models: [{
          id: 'model-1',
          name: '模型 A',
          capability: 'CHAT',
          modelName: 'model-a',
          status: 'ENABLED',
        }],
      },
      {
        id: 'provider-2',
        name: '供应商 B',
        providerType: 'BAILIAN',
        baseUrl: 'https://b.example.com/compatible-mode/v1',
        apiKeyConfigured: true,
        status: 'ENABLED',
        models: [],
      },
    ])
    let resolveModelUpdate: ((value: Response) => void) | undefined
    fetchMock.mockImplementationOnce(() => new Promise((resolve) => {
      resolveModelUpdate = resolve
    }))

    const wrapper = await mountApp()
    await settleApplication()
    await wrapper.find('.row-actions button')?.trigger('click')
    await wrapper.get('input[name="modelName"]').setValue('模型 A 已更新')
    await wrapper.get('[data-testid="model-form"]').trigger('submit')
    await wrapper.findAll('.provider-item')[1]?.trigger('click')

    resolveModelUpdate?.(createResponse(200, {
      id: 'model-1',
      name: '模型 A 已更新',
      capability: 'CHAT',
      modelName: 'model-a',
      status: 'ENABLED',
    }) as Response)
    await settleApplication()

    expect(wrapper.find('.model-empty').text()).toContain('当前供应商还没有模型')
    await wrapper.findAll('.provider-item')[0]?.trigger('click')
    expect(wrapper.get('.model-table').text()).toContain('模型 A 已更新')
  })

  it('保存模型后清除旧测试状态，并忽略保存前发起的测试响应', async () => {
    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-1', username: 'admin' },
    })
    queueResponse(200, [
      {
        id: 'provider-1',
        name: '供应商 A',
        providerType: 'OPENAI_COMPATIBLE',
        baseUrl: 'https://a.example.com/v1',
        apiKeyConfigured: true,
        status: 'ENABLED',
        models: [{
          id: 'model-1',
          name: '模型 A',
          capability: 'CHAT',
          modelName: 'model-a',
          status: 'ENABLED',
        }],
      },
    ])
    let resolveConnectionTest: ((value: Response) => void) | undefined
    fetchMock.mockImplementationOnce(() => new Promise((resolve) => {
      resolveConnectionTest = resolve
    }))
    queueResponse(200, {
      id: 'model-1',
      name: '模型 A 已更新',
      capability: 'CHAT',
      modelName: 'model-a',
      status: 'ENABLED',
    })

    const wrapper = await mountApp()
    await settleApplication()
    await wrapper.get('[data-testid="test-model-model-1"]').trigger('click')
    expect(wrapper.text()).toContain('测试中')

    await wrapper.find('.row-actions button')?.trigger('click')
    await wrapper.get('input[name="modelName"]').setValue('模型 A 已更新')
    await wrapper.get('[data-testid="model-form"]').trigger('submit')
    await settleApplication()

    expect(wrapper.get('.model-table').text()).toContain('尚未测试')
    resolveConnectionTest?.(createResponse(200, {
      success: true,
      detail: '旧配置连接成功',
    }) as Response)
    await settleApplication()
    expect(wrapper.get('.model-table').text()).not.toContain('旧配置连接成功')
  })

  it('已登录后的接口返回 401 时自动清除会话', async () => {
    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-1', username: 'admin' },
    })
    queueResponse(401, {
      type: 'unauthenticated',
      title: '会话已失效',
      status: 401,
      detail: '请重新登录',
      requestId: 'request-3',
    })

    const wrapper = await mountApp()
    await settleApplication()

    expect(wrapper.get('h1').text()).toBe('登录 HaozGPT')
  })

  it('重新登录后忽略旧会话请求迟到的 401', async () => {
    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-1', username: 'admin' },
    })
    queueResponse(200, [])

    const wrapper = await mountApp()
    await settleApplication()

    let resolveStaleRequest: ((value: Response) => void) | undefined
    fetchMock.mockImplementationOnce(() => new Promise((resolve) => {
      resolveStaleRequest = resolve
    }))
    const staleRequest = apiRequest('/api/admin/v1/stale-request').catch(() => undefined)

    queueResponse(401, {
      type: 'unauthenticated',
      title: '会话已失效',
      status: 401,
      detail: '请重新登录',
    })
    await apiRequest('/api/admin/v1/expire-session').catch(() => undefined)
    await settleApplication()
    expect(wrapper.get('h1').text()).toBe('登录 HaozGPT')

    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-2', username: 'admin' },
    })
    queueResponse(200, [])
    await submitLogin(wrapper)
    expect(wrapper.vm.$route.fullPath).toBe('/account/models')

    resolveStaleRequest?.(createResponse(401, {
      type: 'unauthenticated',
      title: '旧会话已失效',
      status: 401,
      detail: '旧请求返回',
    }) as Response)
    await staleRequest
    await settleApplication()

    expect(wrapper.vm.$route.fullPath).toBe('/account/models')
    expect(wrapper.get('h1').text()).toBe('模型配置')
  })

  it('会话检查迟到的 401 不会覆盖后来登录的会话', async () => {
    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-1', username: 'admin' },
    })
    queueResponse(200, [])

    const wrapper = await mountApp()
    await settleApplication()
    const sessionStore = useSessionStore()

    let resolveSessionCheck: ((value: Response) => void) | undefined
    fetchMock.mockImplementationOnce(() => new Promise((resolve) => {
      resolveSessionCheck = resolve
    }))
    const pendingSessionCheck = sessionStore.checkSession()

    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-2', username: 'new-admin' },
    })
    await sessionStore.login('new-admin', 'new-password')
    resolveSessionCheck?.(createResponse(401, {
      type: 'unauthenticated',
      title: '旧会话失效',
      status: 401,
      detail: '旧检查返回',
    }) as Response)
    await pendingSessionCheck
    await settleApplication()

    expect(sessionStore.status).toBe('authenticated')
    expect(sessionStore.user?.username).toBe('new-admin')
    expect(wrapper.vm.$route.fullPath).toBe('/account/models')
  })

  it('并发会话检查复用同一个进行中请求', async () => {
    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-1', username: 'admin' },
    })
    queueResponse(200, [])

    await mountApp()
    await settleApplication()
    const sessionStore = useSessionStore()
    let resolveSessionCheck: ((value: Response) => void) | undefined
    fetchMock.mockImplementationOnce(() => new Promise((resolve) => {
      resolveSessionCheck = resolve
    }))

    const firstCheck = sessionStore.checkSession()
    const secondCheck = sessionStore.checkSession()

    expect(fetchMock.mock.calls.filter(([path]) =>
      String(path) === '/api/admin/v1/auth/session')).toHaveLength(2)

    resolveSessionCheck?.(createResponse(200, {
      authenticated: true,
      user: { id: 'user-2', username: 'latest-admin' },
    }) as Response)
    await Promise.all([firstCheck, secondCheck])
    expect(sessionStore.user?.username).toBe('latest-admin')
  })

  it('工作台中会话失效后重新登录会回到原地址', async () => {
    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-1', username: 'admin' },
    })
    queueResponse(200, [])

    const wrapper = await mountApp()
    await settleApplication()
    queueResponse(200, [])
    await wrapper.get('[data-testid="nav-workbench"]').trigger('click')
    await settleApplication()
    expect(wrapper.get('h1').text()).toBe('工作台')

    queueResponse(401, {
      type: 'unauthenticated',
      title: '会话已失效',
      status: 401,
      detail: '请重新登录',
    })
    await apiRequest('/api/admin/v1/model-providers').catch(() => undefined)
    await settleApplication()

    queueResponse(200, {
      authenticated: true,
      user: { id: 'user-1', username: 'admin' },
    })
    queueResponse(200, [])
    await submitLogin(wrapper)

    expect(wrapper.vm.$route.fullPath).toBe('/workbench')
    expect(wrapper.get('h1').text()).toBe('工作台')
  })

})
