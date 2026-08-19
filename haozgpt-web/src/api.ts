export interface ProblemDetails {
  type?: string
  title?: string
  status?: number
  detail?: string
  requestId?: string
}

export class ApiError extends Error {
  readonly status: number
  readonly problem: ProblemDetails

  /**
   * 保存接口状态码和 Problem Details。
   *
   * @param status HTTP 状态码
   * @param problem Problem Details 响应
   */
  constructor(status: number, problem: ProblemDetails) {
    super(problem.detail || problem.title || `请求失败（${status}）`)
    this.name = 'ApiError'
    this.status = status
    this.problem = problem
  }
}

/**
 * 将接口异常格式化为可排障且不泄露敏感信息的界面文案。
 *
 * @param error 捕获到的异常
 * @param fallback 非接口异常的默认文案
 * @return 包含可选请求标识的安全错误文案
 */
export function apiErrorMessage(error: unknown, fallback: string): string {
  if (!(error instanceof ApiError)) {
    return fallback
  }
  return error.problem.requestId
    ? `${error.message}（请求标识：${error.problem.requestId}）`
    : error.message
}

type UnauthorizedHandler = () => void

let unauthorizedHandler: UnauthorizedHandler | undefined
let authorizationEpoch = 0

/**
 * 标记管理员会话已经切换，使旧请求不能影响新会话。
 */
export function advanceAuthorizationEpoch(): void {
  authorizationEpoch += 1
}

/**
 * 注册全局未认证处理器。
 *
 * @param handler 未认证处理函数
 */
export function setUnauthorizedHandler(handler?: UnauthorizedHandler): void {
  unauthorizedHandler = handler
}

/**
 * 为一次请求创建未认证响应处理器，避免旧会话请求影响新会话。
 *
 * @return 接收 HTTP 状态码的请求级处理函数
 */
export function createUnauthorizedResponseHandler(): (status: number) => void {
  const requestAuthorizationEpoch = authorizationEpoch
  return (status: number): void => {
    if (status === 401 && requestAuthorizationEpoch === authorizationEpoch) {
      unauthorizedHandler?.()
    }
  }
}

/**
 * 使用浏览器 Fetch 请求管理 API。
 *
 * @param path API 路径
 * @param options Fetch 参数
 * @return JSON 响应；204 返回 undefined
 */
export async function apiRequest<T>(
  path: string,
  options: RequestInit = {},
): Promise<T> {
  const handleUnauthorizedResponse = createUnauthorizedResponseHandler()
  const hasJsonBody = options.body !== undefined && !(options.body instanceof FormData)
  const response = await fetch(path, {
    ...options,
    credentials: 'include',
    headers: hasJsonBody
      ? {
          'Content-Type': 'application/json',
          ...options.headers,
        }
      : options.headers,
  })

  if (response.status === 204) {
    return undefined as T
  }

  const responseHasJsonBody = response.headers.get('content-type')?.includes('json')
  const body = responseHasJsonBody ? await response.json() as unknown : undefined

  if (!response.ok) {
    handleUnauthorizedResponse(response.status)
    throw new ApiError(response.status, (body ?? {}) as ProblemDetails)
  }

  return body as T
}
