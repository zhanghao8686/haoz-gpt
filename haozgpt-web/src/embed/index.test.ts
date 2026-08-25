import { afterEach, describe, expect, it, vi } from 'vitest'
import { initHaozGPTEmbed } from './index'

describe('HaozGPT 嵌入脚本', () => {
  afterEach(() => {
    document.body.innerHTML = ''
    vi.restoreAllMocks()
  })

  it('同一容器重复初始化复用实例且不重复注册消息监听', () => {
    const container = document.createElement('div')
    document.body.append(container)
    const addEventListener = vi.spyOn(window, 'addEventListener')

    const first = initHaozGPTEmbed({
      channelKey: 'embed-key',
      container,
      baseUrl: 'https://haozgpt.example.com',
    })
    const second = initHaozGPTEmbed({
      channelKey: 'embed-key',
      container,
      baseUrl: 'https://haozgpt.example.com',
    })

    expect(second).toBe(first)
    expect(container.querySelectorAll('iframe')).toHaveLength(1)
    expect(addEventListener.mock.calls.filter(([type]) => type === 'message'))
      .toHaveLength(1)
  })

  it('只接受目标 iframe 且来源匹配的 postMessage', () => {
    const container = document.createElement('div')
    document.body.append(container)
    const instance = initHaozGPTEmbed({
      channelKey: 'embed-key',
      container,
      baseUrl: 'https://haozgpt.example.com',
    })
    const iframe = instance.iframe

    window.dispatchEvent(new MessageEvent('message', {
      origin: 'https://evil.example.com',
      source: iframe.contentWindow,
      data: { type: 'haozgpt:embed:resize', height: 680 },
    }))
    expect(iframe.style.height).not.toBe('680px')

    window.dispatchEvent(new MessageEvent('message', {
      origin: 'https://haozgpt.example.com',
      source: window,
      data: { type: 'haozgpt:embed:resize', height: 680 },
    }))
    expect(iframe.style.height).not.toBe('680px')

    window.dispatchEvent(new MessageEvent('message', {
      origin: 'https://haozgpt.example.com',
      source: iframe.contentWindow,
      data: { type: 'haozgpt:embed:resize', height: 680 },
    }))
    expect(iframe.style.height).toBe('680px')

    instance.collapse()
    expect(iframe.hidden).toBe(true)
    instance.expand()
    expect(iframe.hidden).toBe(false)
    instance.destroy()
    expect(container.querySelector('iframe')).toBeNull()
  })
})
