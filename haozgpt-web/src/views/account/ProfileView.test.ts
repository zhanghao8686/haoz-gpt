import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { useSessionStore } from '../../stores/session'
import ProfileView from './ProfileView.vue'

const fetchMock = vi.fn<typeof fetch>()

/**
 * 创建 JSON Fetch 响应。
 *
 * @param status HTTP 状态码
 * @param body JSON 响应
 * @return Fetch 响应
 */
function response(status: number, body: unknown): Response {
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: { get: () => 'application/json' },
    json: async () => body,
  } as unknown as Response
}

describe('个人信息页面', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
  })

  it('读取资料、保存展示名并同步当前会话摘要', async () => {
    fetchMock.mockImplementation(async (_input, options) => {
      if (options?.method === 'PUT') {
        return response(200, {
          id: 1,
          username: 'admin',
          displayName: '张浩',
          status: 'ENABLED',
          createdAt: '2026-08-01T08:00:00Z',
          lastLoginAt: '2026-08-18T08:00:00Z',
        })
      }
      return response(200, {
        id: 1,
        username: 'admin',
        displayName: 'admin',
        status: 'ENABLED',
        createdAt: '2026-08-01T08:00:00Z',
        lastLoginAt: '2026-08-18T08:00:00Z',
      })
    })
    const pinia = createPinia()
    setActivePinia(pinia)
    const sessionStore = useSessionStore()
    sessionStore.status = 'authenticated'
    sessionStore.user = { id: 1, username: 'admin' }
    const wrapper = mount(ProfileView, {
      global: { plugins: [pinia] },
    })
    await flushPromises()

    expect(wrapper.get('input[name="username"]').attributes('readonly')).toBeDefined()
    expect((wrapper.get('input[name="displayName"]').element as HTMLInputElement).value)
      .toBe('admin')
    expect(wrapper.text()).toContain('正常')

    await wrapper.get('input[name="displayName"]').setValue(' 张浩 ')
    await wrapper.get('[data-testid="profile-form"]').trigger('submit')
    await flushPromises()

    expect(fetchMock).toHaveBeenLastCalledWith(
      '/api/admin/v1/account/profile',
      expect.objectContaining({
        method: 'PUT',
        body: JSON.stringify({ displayName: '张浩' }),
      }),
    )
    expect(sessionStore.user?.displayName).toBe('张浩')
    expect(wrapper.text()).toContain('个人资料已保存')
  })

  it('资料请求失败时展示请求标识', async () => {
    fetchMock.mockResolvedValue(response(500, {
      title: '资料加载失败',
      detail: '数据库暂时不可用',
      status: 500,
      requestId: 'profile-request-1',
    }))
    const pinia = createPinia()
    setActivePinia(pinia)
    const wrapper = mount(ProfileView, {
      global: { plugins: [pinia] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('数据库暂时不可用')
    expect(wrapper.text()).toContain('profile-request-1')
  })
})
