export interface HaozGPTEmbedOptions {
  channelKey: string
  container: HTMLElement | string
  baseUrl?: string
  height?: number
}

export interface HaozGPTEmbedInstance {
  iframe: HTMLIFrameElement
  collapse: () => void
  expand: () => void
  destroy: () => void
}

const instances = new WeakMap<HTMLElement, HaozGPTEmbedInstance>()

/**
 * 在指定容器中初始化一个 HaozGPT iframe。
 *
 * @param options 渠道、容器和服务地址
 * @return 可控制和销毁的嵌入实例
 */
export function initHaozGPTEmbed(
  options: HaozGPTEmbedOptions,
): HaozGPTEmbedInstance {
  const container = resolveContainer(options.container)
  const existing = instances.get(container)
  if (existing) {
    return existing
  }
  if (!/^[A-Za-z0-9_-]{1,64}$/.test(options.channelKey)) {
    throw new Error('channelKey 格式无效')
  }
  const baseUrl = new URL(options.baseUrl ?? defaultBaseUrl())
  const iframeOrigin = baseUrl.origin
  const iframe = document.createElement('iframe')
  iframe.src = new URL(
    `/embed/${encodeURIComponent(options.channelKey)}`,
    baseUrl,
  ).toString()
  iframe.title = 'HaozGPT 智能咨询'
  iframe.loading = 'lazy'
  iframe.referrerPolicy = 'strict-origin-when-cross-origin'
  iframe.style.width = '100%'
  iframe.style.height = `${boundedHeight(options.height ?? 640)}px`
  iframe.style.border = '0'
  iframe.style.display = 'block'

  const handleMessage = (event: MessageEvent): void => {
    if (
      event.origin !== iframeOrigin
      || event.source !== iframe.contentWindow
      || !event.data
      || typeof event.data !== 'object'
    ) {
      return
    }
    const data = event.data as Record<string, unknown>
    if (
      data.type === 'haozgpt:embed:resize'
      && typeof data.height === 'number'
    ) {
      iframe.style.height = `${boundedHeight(data.height)}px`
    }
  }

  const instance: HaozGPTEmbedInstance = {
    iframe,
    collapse: () => {
      iframe.hidden = true
    },
    expand: () => {
      iframe.hidden = false
    },
    destroy: () => {
      window.removeEventListener('message', handleMessage)
      iframe.remove()
      instances.delete(container)
    },
  }
  instances.set(container, instance)
  window.addEventListener('message', handleMessage)
  container.append(iframe)
  return instance
}

/**
 * 解析挂载容器。
 *
 * @param container DOM 元素或选择器
 * @return 挂载元素
 */
function resolveContainer(container: HTMLElement | string): HTMLElement {
  const element = typeof container === 'string'
    ? document.querySelector<HTMLElement>(container)
    : container
  if (!element) {
    throw new Error('HaozGPT 嵌入容器不存在')
  }
  return element
}

/**
 * 获取当前嵌入脚本所属服务地址。
 *
 * @return HaozGPT 服务根地址
 */
function defaultBaseUrl(): string {
  const currentScript = document.currentScript
  if (currentScript instanceof HTMLScriptElement && currentScript.src) {
    return new URL(currentScript.src).origin
  }
  return window.location.origin
}

/**
 * 限制 iframe 高度，避免跨页面消息造成异常布局。
 *
 * @param height 请求高度
 * @return 安全高度
 */
function boundedHeight(height: number): number {
  return Math.min(1200, Math.max(320, Math.round(height)))
}

declare global {
  interface Window {
    HaozGPT?: {
      init: typeof initHaozGPTEmbed
    }
  }
}

if (typeof window !== 'undefined') {
  window.HaozGPT = {
    init: initHaozGPTEmbed,
  }
}
