import { expect, test, type APIResponse, type Page } from '@playwright/test'

const fullStackEnabled = process.env.HAOZGPT_E2E_FULLSTACK === 'true'

interface DocumentStatus {
  id: number
  processingStatus: string
  activeIndexVersion?: number | null
}

/**
 * 等待指定管理端创建请求，并返回响应中的数字主键。
 *
 * @param page 浏览器页面
 * @param path 请求路径
 * @return 创建资源的主键
 */
async function createdId(page: Page, path: string): Promise<number> {
  const response = await page.waitForResponse((candidate) =>
    candidate.request().method() === 'POST'
    && new URL(candidate.url()).pathname === path,
  )
  expect(response.ok()).toBe(true)
  const body = await response.json() as { id?: unknown }
  expect(typeof body.id).toBe('number')
  return body.id as number
}

/**
 * 从 SSE 响应中读取事件名称。
 *
 * @param response Playwright API 响应
 * @return 按发送顺序排列的事件名称
 */
async function sseEventNames(response: APIResponse): Promise<string[]> {
  expect(response.ok()).toBe(true)
  expect(response.headers()['content-type']).toContain('text/event-stream')
  return (await response.text())
    .split('\n')
    .filter((line) => line.startsWith('event:'))
    .map((line) => line.slice('event:'.length).trim())
}

/**
 * 刷新知识库，直到指定文档完成处理。
 *
 * @param page 浏览器页面
 * @param knowledgeBaseId 知识库主键
 * @param documentId 文档主键
 */
async function waitForDocumentAvailable(
  page: Page,
  knowledgeBaseId: number,
  documentId: number,
): Promise<void> {
  await expect.poll(async () => {
    const response = await page.context().request.get(
      `/api/admin/v1/knowledge-bases/${knowledgeBaseId}/documents`,
    )
    if (!response.ok()) {
      return ''
    }
    const documents = await response.json() as DocumentStatus[]
    const document = documents.find(({ id }) => id === documentId)
    return `${document?.processingStatus ?? ''}:${document?.activeIndexVersion ?? ''}`
  }, {
    timeout: 90_000,
    intervals: [500, 1_000, 2_000],
  }).toMatch(/^AVAILABLE:\d+$/)

  await page.getByTestId('refresh-knowledge-button').click()
  await expect(page.getByRole('row').filter({ hasText: 'acceptance.md' })).toContainText('可用')
}

/**
 * 等待异步删除完成，直到默认文档列表不再返回指定文档。
 *
 * @param page 浏览器页面
 * @param knowledgeBaseId 知识库主键
 * @param documentId 文档主键
 */
async function waitForDocumentDeleted(
  page: Page,
  knowledgeBaseId: number,
  documentId: number,
): Promise<void> {
  await expect.poll(async () => {
    const response = await page.context().request.get(
      `/api/admin/v1/knowledge-bases/${knowledgeBaseId}/documents`,
    )
    if (!response.ok()) {
      return false
    }
    const documents = await response.json() as DocumentStatus[]
    return documents.every(({ id }) => id !== documentId)
  }, {
    timeout: 90_000,
    intervals: [500, 1_000, 2_000],
  }).toBe(true)
}

test.skip(!fullStackEnabled, '仅在 Compose 验证中运行')

test('@compose 真实服务完成平台闭环、公开聊天和开放 API 调用', async ({ page }) => {
  test.setTimeout(180_000)

  await page.goto('/')

  await page.getByLabel('用户名').fill('admin')
  await page.getByLabel('密码').fill('verify-administrator-password')
  await page.getByRole('button', { name: '登录' }).click()
  await expect(page).toHaveURL(/\/portal$/)
  await expect(page.getByRole('heading', { name: '开始一段新对话' })).toBeVisible()

  await page.getByTestId('nav-account').click()
  await page.getByTestId('account-nav-models').click()
  await expect(page).toHaveURL(/\/account\/models$/)
  await expect(page.getByRole('heading', { name: '模型配置' })).toBeVisible()

  const providerForm = page.getByTestId('provider-form')
  await providerForm.getByLabel('名称 必填').fill('验收模型服务')
  await providerForm.getByLabel('Base URL 必填').fill('http://model-mock:8080/v1')
  await providerForm.getByLabel(/API Key/).fill('verify-model-key')
  const providerIdPromise = createdId(page, '/api/admin/v1/model-providers')
  await providerForm.getByRole('button', { name: '创建供应商' }).click()
  const providerId = await providerIdPromise

  const modelForm = page.getByTestId('model-form')
  await modelForm.getByLabel('配置名称 必填').fill('验收对话模型')
  await modelForm.getByLabel('供应商模型名 必填').fill('verify-chat')
  const chatModelIdPromise = createdId(
    page,
    `/api/admin/v1/model-providers/${providerId}/models`,
  )
  await modelForm.getByRole('button', { name: '创建模型' }).click()
  const chatModelId = await chatModelIdPromise
  const chatRow = page.getByRole('row').filter({ hasText: '验收对话模型' })
  await chatRow.getByRole('button', { name: '测试' }).click()
  await expect(chatRow.getByText('对话模型连接成功')).toBeVisible()

  await modelForm.getByLabel('配置名称 必填').fill('验收向量模型')
  await modelForm.getByLabel('能力 必填').selectOption('EMBEDDING')
  await modelForm.getByLabel('供应商模型名 必填').fill('verify-embedding')
  await modelForm.getByLabel('Embedding 维度 正整数').fill('3')
  const embeddingModelIdPromise = createdId(
    page,
    `/api/admin/v1/model-providers/${providerId}/models`,
  )
  await modelForm.getByRole('button', { name: '创建模型' }).click()
  const embeddingModelId = await embeddingModelIdPromise
  const embeddingRow = page.getByRole('row').filter({ hasText: '验收向量模型' })
  await embeddingRow.getByRole('button', { name: '测试' }).click()
  await expect(embeddingRow.getByText(/Embedding 模型连接成功.*实际维度 3/)).toBeVisible()

  await page.getByTestId('nav-knowledge').click()
  await page.getByTestId('new-knowledge-button').click()
  const knowledgeForm = page.getByTestId('knowledge-create-form')
  await knowledgeForm.getByLabel('名称').fill('验收知识库')
  await knowledgeForm.getByLabel('说明').fill('真实 Compose 验收')
  await knowledgeForm.getByLabel('Embedding 模型').selectOption({ label: '验收向量模型' })
  const knowledgeBaseIdPromise = createdId(page, '/api/admin/v1/knowledge-bases')
  await knowledgeForm.getByRole('button', { name: '创建并导入文档' }).click()
  const knowledgeBaseId = await knowledgeBaseIdPromise
  await expect(page).toHaveURL(new RegExp(`/knowledge/${knowledgeBaseId}/datasets$`))

  await page.locator('input[name="documentFile"]').setInputFiles({
    name: 'acceptance.md',
    mimeType: 'text/markdown',
    buffer: Buffer.from('# HaozGPT\n\n真实全栈验收文档。'),
  })
  const documentIdPromise = createdId(
    page,
    `/api/admin/v1/knowledge-bases/${knowledgeBaseId}/documents`,
  )
  await page.getByTestId('upload-form').getByRole('button', { name: '上传文档' }).click()
  const documentId = await documentIdPromise
  await waitForDocumentAvailable(page, knowledgeBaseId, documentId)

  await page.getByTestId('knowledge-nav-search').click()
  await page.locator('textarea[name="retrievalQuery"]').fill('真实全栈验收文档是什么？')
  await page.getByTestId('retrieval-mode-hybrid').click()
  await page.getByTestId('retrieval-form').getByRole('button', { name: '开始检索' }).click()
  await expect(page.locator('.citation-item').filter({ hasText: 'acceptance.md' })).toBeVisible()

  await page.getByTestId('nav-workbench').click()
  await page.locator('.workbench-home__actions').getByRole('link', { name: '创建 Agent' }).click()
  const agentForm = page.getByTestId('agent-create-form')
  await agentForm.locator('input[name="agentName"]').fill('验收助手')
  await agentForm.locator('input[name="agentDescription"]').fill('真实服务主流程')
  await agentForm.locator('select[name="agentModelConfigId"]')
    .selectOption({ label: '验收对话模型' })
  await agentForm.getByRole('checkbox', { name: '验收知识库' }).check()
  const agentIdPromise = createdId(page, '/api/admin/v1/agents')
  await agentForm.getByRole('button', { name: '创建并继续配置' }).click()
  const agentId = await agentIdPromise
  await expect(page).toHaveURL(new RegExp(`/workbench/agents/${agentId}/settings$`))

  const workflowResponse = await page.context().request.post(
    `/api/admin/v1/agents/${agentId}/workflow-drafts`,
    {
      headers: {
        Origin: process.env.HAOZGPT_E2E_BASE_URL ?? '',
      },
      data: {
        workflow: {
          schemaVersion: 1,
          nodes: [
            {
              id: 'start',
              type: 'START',
              name: '流程开始',
              position: { x: 90, y: 270 },
              config: {},
            },
            {
              id: 'knowledge',
              type: 'KNOWLEDGE',
              name: '知识库检索',
              position: { x: 390, y: 270 },
              config: {
                knowledgeBaseIds: [knowledgeBaseId],
                retrievalMode: 'HYBRID',
                queryOptimization: true,
                citationTokenBudget: 3000,
              },
            },
            {
              id: 'llm',
              type: 'LLM',
              name: '生成回答',
              position: { x: 690, y: 270 },
              config: {
                modelConfigId: chatModelId,
                prompt: '根据知识库上下文回答。',
                stream: true,
              },
            },
            {
              id: 'end',
              type: 'END',
              name: '回复用户',
              position: { x: 990, y: 270 },
              config: {
                outputTemplate: '{{llm.output}}',
              },
            },
          ],
          edges: [
            {
              id: 'edge-start-knowledge',
              sourceNodeId: 'start',
              sourcePort: 'output',
              targetNodeId: 'knowledge',
              targetPort: 'input',
            },
            {
              id: 'edge-knowledge-llm',
              sourceNodeId: 'knowledge',
              sourcePort: 'output',
              targetNodeId: 'llm',
              targetPort: 'input',
            },
            {
              id: 'edge-llm-end',
              sourceNodeId: 'llm',
              sourcePort: 'output',
              targetNodeId: 'end',
              targetPort: 'input',
            },
          ],
        },
      },
    },
  )
  expect(workflowResponse.status()).toBe(201)

  await page.getByTestId('agent-nav-workflow').click()
  await expect(page).toHaveURL(new RegExp(`/workbench/agents/${agentId}/workflow$`))
  await expect(page.getByText('草稿 v1')).toBeVisible()
  await expect(page.getByTestId('save-workflow-button')).toBeVisible()

  await page.getByTestId('agent-nav-debug').click()
  await page.getByLabel('输入消息').fill('请测试停止生成')
  await page.getByRole('button', { name: '发送消息' }).click()
  await expect(page.locator('.chat-markdown').last()).toHaveText('真实全栈')
  await page.getByRole('button', { name: '停止生成' }).click()
  await expect(page.getByText('已停止生成')).toBeVisible()

  await page.getByLabel('输入消息').fill('请返回验收结果')
  await page.getByRole('button', { name: '发送消息' }).click()
  await expect(page.locator('.chat-markdown').last()).toHaveText('真实全栈')
  await expect(page.getByText('真实全栈回答', { exact: true }).first()).toBeVisible()
  await expect(page.getByText('acceptance.md', { exact: true }).first()).toBeVisible()
  await expect(page.getByTestId('run-panel')).toContainText('运行完成')
  await expect(page.getByTestId('run-panel')).toContainText('检索知识')

  await page.getByTestId('agent-nav-publish').click()
  await page.getByRole('button', { name: '发布当前草稿' }).click()
  await expect(page.getByText('线上版本 v1')).toBeVisible()
  await page.getByLabel('Token 名称').fill('Compose 验收 Token')
  await page.getByTestId('api-token-form').getByRole('button', { name: '创建 Token' }).click()
  const token = await page.locator('.one-time-token code').textContent()
  expect(token).toMatch(/^hzg_/)

  await page.getByTestId('nav-portal').click()
  await expect(page.getByText('验收助手', { exact: true })).toBeVisible()
  const conversationIdPromise = createdId(page, '/api/admin/v1/portal/conversations')
  await page.getByTestId(`create-conversation-${agentId}`).click()
  const conversationId = await conversationIdPromise
  await expect(page).toHaveURL(new RegExp(`/portal/chats/${conversationId}$`))

  await page.getByLabel('输入消息').fill('正式门户如何使用知识库？')
  await page.getByRole('button', { name: '发送消息' }).click()
  await expect(page.locator('.chat-message--user .chat-plain-text'))
    .toHaveText('正式门户如何使用知识库？')
  await expect(page.getByText('真实全栈回答', { exact: true }).first()).toBeVisible()
  await expect(page.getByText('acceptance.md', { exact: true }).first()).toBeVisible()
  await expect(page.getByTestId('run-panel')).toContainText('运行完成')

  await page.reload()
  await expect(page).toHaveURL(new RegExp(`/portal/chats/${conversationId}$`))
  await expect(page.locator('.chat-message--user .chat-plain-text'))
    .toHaveText('正式门户如何使用知识库？')
  await expect(page.getByText('真实全栈回答', { exact: true })).toBeVisible()
  await expect(page.getByText('acceptance.md', { exact: true }).first()).toBeVisible()

  await page.getByTestId('nav-account').click()
  await page.getByTestId('account-nav-usage').click()
  await expect(page.getByRole('heading', { name: '使用记录' })).toBeVisible()
  const publishedUsageRow = page.getByRole('row')
    .filter({ hasText: '验收助手' })
    .filter({ hasText: '正式发布' })
  await expect(publishedUsageRow.first()).toContainText('成功')

  await page.goto(`/chat/${agentId}`)
  await expect(page.getByTestId('platform-shell')).toHaveCount(0)
  await expect(page.getByRole('heading', { name: '验收助手', level: 1 })).toBeVisible()
  await page.getByLabel('输入消息').fill('验证公开聊天')
  await page.getByRole('button', { name: '发送消息' }).click()
  await expect(page.getByText('真实全栈回答', { exact: true }).first()).toBeVisible()
  await expect(page.getByText('acceptance.md', { exact: true }).first()).toBeVisible()

  const openApiResponse = await page.context().request.post(`/api/open/v1/agents/${agentId}/runs`, {
    headers: {
      Accept: 'text/event-stream',
      Authorization: `Bearer ${token}`,
    },
    data: {
      message: '验证开放 API',
      sessionId: 'compose-publication',
    },
  })
  const openApiEvents = await sseEventNames(openApiResponse)
  expect(openApiEvents[0]).toBe('run_started')
  expect(openApiEvents).toContain('citation')
  expect(openApiEvents).toContain('text_delta')
  expect(openApiEvents.at(-1)).toBe('run_completed')

  await page.goto(`/knowledge/${knowledgeBaseId}/datasets`)
  page.once('dialog', dialog => dialog.accept())
  const deleteResponsePromise = page.waitForResponse((candidate) =>
    candidate.request().method() === 'DELETE'
    && new URL(candidate.url()).pathname === `/api/admin/v1/knowledge-documents/${documentId}`,
  )
  await page.getByTestId(`delete-document-${documentId}`).click()
  expect((await deleteResponsePromise).ok()).toBe(true)
  await waitForDocumentDeleted(page, knowledgeBaseId, documentId)
  await page.getByTestId('refresh-knowledge-button').click()
  await expect(page.getByRole('row').filter({ hasText: 'acceptance.md' })).toHaveCount(0)

  await page.getByTestId('knowledge-nav-search').click()
  await page.locator('textarea[name="retrievalQuery"]').fill('真实全栈验收文档是什么？')
  await page.getByTestId('retrieval-mode-hybrid').click()
  await page.getByTestId('retrieval-form').getByRole('button', { name: '开始检索' }).click()
  await expect(page.getByTestId('knowledge-insufficient')).toBeVisible()
  await expect(page.locator('.citation-item')).toHaveCount(0)

  expect(chatModelId).toBeGreaterThan(0)
  expect(embeddingModelId).toBeGreaterThan(0)
})
