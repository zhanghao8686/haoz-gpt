# 开放平台接入

HaozGPT 开放接口统一使用 `/api/open/v1` 前缀。生产环境不依赖 Swagger UI；
本文和版本化 OpenAPI JSON 是接入依据。管理员显式开启 Springdoc 后，可在
`/v3/api-docs/open-api` 获取当前接口定义。

## 准备 API Key

管理员在“开放平台”创建 API Key，并配置 Scope、Agent 或知识库范围、IP
白名单、分钟限额、每日额度和有效期。Key 明文只展示一次，请交给密钥管理
服务或环境变量保存，不要写入仓库、浏览器存储、日志或工单。

每个请求至少携带：

```http
Authorization: Bearer <YOUR_API_KEY>
X-Request-Id: <YOUR_REQUEST_ID>
X-Trace-Id: <YOUR_TRACE_ID>
```

- `X-Request-Id` 最长 64 字符；缺失或格式非法时服务端生成新值并通过响应头返回。
- `X-Trace-Id` 用于跨请求排障；知识问答缺失时会回退为 Request ID。
- 写接口要求 `Idempotency-Key`，同一 Key 和相同请求可在 24 小时内安全重放，
  且 HTTP 状态和 JSON 结构与首次响应一致；同一 Key 对应不同请求会返回冲突。
  业务执行失败后可以使用相同 Key 重试，不会被中间 `PROCESSING` 状态长期阻塞。
- 不要发送管理端 Cookie。开放接口只接受独立 Bearer API Key。

## Scope

| Scope | 用途 |
|---|---|
| `KNOWLEDGE_READ` | 查询知识库、任务和分片 |
| `KNOWLEDGE_WRITE` | 创建知识库、上传文档和维护分片 |
| `KNOWLEDGE_SEARCH` | 知识检索 |
| `KNOWLEDGE_CHAT` | 知识问答 |
| `AGENT_CHAT` | 创建 Agent 会话、运行和停止 |
| `CONVERSATION_READ` | 查询会话消息 |
| `TOOL_CONFIRM` | 确认或拒绝工具调用 |
| `FEEDBACK_WRITE` | 提交回答反馈 |
| `WEBHOOK_READ` | 查询当前 Key 的 Webhook 投递 |

API Key 还可以限制可访问的 Agent 和知识库主键。某类资源主键集合为空表示
不限制该类资源；非空时只允许访问集合中的资源。Scope 合法但资源不在授权
范围内时，请求仍会被拒绝。

## Agent 会话

创建会话：

```bash
curl --request POST \
  --url "${HAOZGPT_BASE_URL}/api/open/v1/agents/${AGENT_ID}/conversations" \
  --header "Authorization: Bearer <YOUR_API_KEY>" \
  --header "Content-Type: application/json" \
  --header "Idempotency-Key: <UNIQUE_IDEMPOTENCY_KEY>" \
  --header "X-Request-Id: <YOUR_REQUEST_ID>" \
  --data '{"externalConversationId":"crm-case-42","title":"售后咨询"}'
```

JSON 回答：

```bash
curl --request POST \
  --url "${HAOZGPT_BASE_URL}/api/open/v1/agents/${AGENT_ID}/conversations/${CONVERSATION_ID}/runs" \
  --header "Authorization: Bearer <YOUR_API_KEY>" \
  --header "Accept: application/json" \
  --header "Content-Type: application/json" \
  --header "X-Request-Id: <YOUR_REQUEST_ID>" \
  --header "X-Trace-Id: <YOUR_TRACE_ID>" \
  --data '{"message":"请概括退款规则"}'
```

SSE 回答使用同一路径，并将 `Accept` 改为 `text/event-stream`。常见事件：

| 事件 | 说明 |
|---|---|
| `run_started` | 已创建运行，包含 `runId` 和 Request ID |
| `intent_detected` | 已完成意图识别 |
| `node_started` / `node_output` / `node_failed` | 工作流公开节点进度 |
| `text_delta` | 增量文本，读取 `data` JSON 中的 `delta` |
| `handoff_required` | 需要人工接管 |
| `run_completed` | 运行成功，包含最终输出和耗时 |
| `run_cancelled` | 运行已取消 |
| `run_failed` | 运行失败，包含稳定错误类型和脱敏说明 |

可运行示例：

```bash
export HAOZGPT_BASE_URL="http://localhost:8080"
export HAOZGPT_API_KEY="<YOUR_API_KEY>"
export HAOZGPT_AGENT_ID="<AGENT_ID>"
export HAOZGPT_CONVERSATION_ID="<CONVERSATION_ID>"
node docs/examples/open-api-sse.mjs
```

服务端支持停止运行：

```text
POST /api/open/v1/agents/{agentId}/conversations/{conversationId}/runs/{runId}/stop
```

消息查询：

```text
GET /api/open/v1/conversations/{conversationId}/messages
```

## 知识接口

开放知识接口包括：

- `GET/POST /api/open/v1/knowledge-bases`
- `POST /api/open/v1/knowledge-bases/{knowledgeBaseId}/documents`
- `GET /api/open/v1/knowledge-tasks/{taskId}`
- `GET/PUT/DELETE /api/open/v1/knowledge-documents/{documentId}/chunks`
- `POST /api/open/v1/knowledge-bases/{knowledgeBaseId}/search`
- `POST /api/open/v1/knowledge-bases/{knowledgeBaseId}/answers`

创建、上传、替换和删除等写操作必须携带唯一的 `Idempotency-Key`。上传接口
使用 `multipart/form-data`，服务端按文件摘要处理幂等，不会把文件正文写入
开放访问日志。

## Webhook

管理员为 API Key 创建 Webhook 订阅时，系统只展示一次签名密钥。回调地址
必须使用公网 HTTP 或 HTTPS，并同时满足订阅允许主机列表和平台 SSRF 策略。

每次投递包含：

```http
Content-Type: application/json
X-HaozGPT-Delivery: <DELIVERY_ID>
X-HaozGPT-Event: <EVENT_TYPE>
X-HaozGPT-Timestamp: <UNIX_SECONDS>
X-HaozGPT-Signature: v1=<HEX_HMAC_SHA256>
```

签名原文为：

```text
<timestamp>.<raw_request_body>
```

接收端必须使用原始请求字节计算 HMAC-SHA256，使用常量时间比较，并拒绝超过
5 分钟的时间戳。不要先解析再重新序列化 JSON，否则字节变化会导致验签失败。

可运行接收端：

```bash
export HAOZGPT_WEBHOOK_SECRET="<YOUR_WEBHOOK_SIGNING_SECRET>"
export PORT="8787"
node docs/examples/webhook-receiver.mjs
```

投递使用数据库租约。HTTP `408`、`429` 和 `5xx` 或网络失败允许重试，最多
尝试 3 次；其他 `4xx` 直接进入失败终态。管理员可在开放平台查看投递记录并
手工重试，开放调用方可使用：

```text
GET /api/open/v1/webhooks/deliveries
```

## 错误与排障

错误响应使用 `application/problem+json`：

```json
{
  "type": "urn:haozgpt:problem:open-api-scope-denied",
  "title": "开放 API Scope 不足",
  "status": 403,
  "detail": "当前 API Key 缺少要求的 Scope",
  "requestId": "<YOUR_REQUEST_ID>"
}
```

管理端通过以下接口按 Request ID、Trace ID、API Key、路径模板和响应状态查询：

```text
GET /api/admin/v1/open-platform/access-logs
```

访问日志只保存结构化事实和脱敏错误摘要，不保存 Authorization、Cookie、
API Key 明文或请求正文。提交排障信息时优先提供 Request ID、Trace ID、
路径模板、状态码和发生时间。

## 管理端归档治理

归档与恢复只对已登录管理员开放，不属于 `/api/open/v1`，开放 API Key 不能调用。管理端入口包括：

```text
GET  /api/admin/v1/operations/archive-resource-types
GET  /api/admin/v1/operations/archive-policies
POST /api/admin/v1/operations/archive-policies
PUT  /api/admin/v1/operations/archive-policies/{policyId}/enabled
POST /api/admin/v1/operations/archive-policies/{policyId}/preview
GET  /api/admin/v1/operations/archive-batches
GET  /api/admin/v1/operations/archive-batches/{batchId}/items
POST /api/admin/v1/operations/archive-batches/{batchId}/execute
POST /api/admin/v1/operations/archive-batches/{batchId}/restore
```

定时策略按 UTC Cron 解释，可通过启停接口控制。执行归档会在冷存储校验成功后
清理热数据，必须二次确认；进入清理阶段后不可取消，清理前取消会把批次回退到
可重新预览执行的状态。具备已验证清单的失败批次仍可查看清单并执行修复性恢复。
恢复支持整批或资源主键选择；依赖记录会优先恢复，未选择对象损坏不阻断健康对象
的选择恢复，重复恢复幂等，主键内容冲突时停止且不覆盖现有数据。

## 最小客户端

`docs/examples/open-api-client.mjs` 提供原生 `fetch` 封装、会话创建和 JSON
运行示例：

```bash
export HAOZGPT_BASE_URL="http://localhost:8080"
export HAOZGPT_API_KEY="<YOUR_API_KEY>"
export HAOZGPT_AGENT_ID="<AGENT_ID>"
node docs/examples/open-api-client.mjs
```
