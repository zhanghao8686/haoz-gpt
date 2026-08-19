import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import { useSessionStore } from '../stores/session'
import AccountLayout from './AccountLayout.vue'

const fetchMock = vi.fn<typeof fetch>()

/**
 * 创建最小 Fetch 响应。
 *
 * @param status HTTP 状态码
 * @return Fetch 响应
 */
function response(status: number): Response {
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: { get: () => null },
  } as unknown as Response
}

describe('账号布局', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
  })

  it('提供资料、模型、使用记录和退出入口', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const sessionStore = useSessionStore()
    sessionStore.status = 'authenticated'
    sessionStore.user = { id: 1, username: 'admin', displayName: '张浩' }
    fetchMock.mockResolvedValue(response(204))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        {
          path: '/account',
          component: AccountLayout,
          children: [
            { path: 'profile', component: { template: '<div>个人资料内容</div>' } },
            { path: 'models', component: { template: '<div>模型配置内容</div>' } },
            { path: 'usage', component: { template: '<div>使用记录内容</div>' } },
          ],
        },
        { path: '/login', component: { template: '<div>登录页面</div>' } },
      ],
    })
    await router.push('/account/profile')
    const wrapper = mount({ template: '<RouterView />' }, {
      global: { plugins: [pinia, router] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('张浩')
    expect(wrapper.get('[data-testid="account-nav-profile"]').attributes('href'))
      .toBe('/account/profile')
    expect(wrapper.get('[data-testid="account-nav-models"]').attributes('href'))
      .toBe('/account/models')
    expect(wrapper.get('[data-testid="account-nav-usage"]').attributes('href'))
      .toBe('/account/usage')
    expect(wrapper.text()).toContain('个人资料内容')

    await wrapper.get('[data-testid="account-logout-button"]').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/auth/logout',
      expect.objectContaining({ method: 'POST' }),
    )
    expect(router.currentRoute.value.fullPath).toBe('/login')
    expect(sessionStore.status).toBe('unauthenticated')
  })

  it('退出按钮具有可访问名称且退出失败时保留错误提示', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const sessionStore = useSessionStore()
    sessionStore.status = 'authenticated'
    sessionStore.user = { id: 1, username: 'admin', displayName: '张浩' }
    fetchMock.mockRejectedValue(new Error('network unavailable'))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        {
          path: '/account',
          component: AccountLayout,
          children: [
            { path: 'profile', component: { template: '<div>个人资料内容</div>' } },
            { path: 'models', component: { template: '<div>模型配置内容</div>' } },
            { path: 'usage', component: { template: '<div>使用记录内容</div>' } },
          ],
        },
        { path: '/login', component: { template: '<div>登录页面</div>' } },
      ],
    })
    await router.push('/account/profile')
    const wrapper = mount({ template: '<RouterView />' }, {
      global: { plugins: [pinia, router] },
    })
    await flushPromises()

    const logoutButton = wrapper.get('[data-testid="account-logout-button"]')
    expect(logoutButton.attributes('title')).toBe('退出登录')
    expect(logoutButton.attributes('aria-label')).toBe('退出登录')

    await logoutButton.trigger('click')
    await flushPromises()

    expect(wrapper.get('[role="alert"]').text()).toContain('退出失败，请稍后重试')
    expect(router.currentRoute.value.fullPath).toBe('/account/profile')
    expect(sessionStore.status).toBe('authenticated')
  })
})
