# HaozGPT

> 开源、自托管的 AI Agent 应用开发平台。

## 项目介绍

HaozGPT 是一个面向开发者和业务人员的 AI Agent 应用开发平台。它不只是一个大模型聊天页面，而是将**模型接入、知识库构建、RAG 检索、Agent 配置、调试验证和正式发布**整合到同一套工作台中，帮助用户从一份业务文档开始，逐步构建出可以在门户或 API 中正式使用的 AI 应用。

平台采用自托管架构，模型服务、原始文件、业务数据和向量索引均由使用者自行管理。模型供应商可以替换，知识来源可以追溯，Agent 草稿与线上发布版本相互隔离，适合用于企业内部知识问答、制度助手、产品支持、个人知识库和业务流程自动化等场景。

HaozGPT 使用 Vue 3、Spring Boot 4、PostgreSQL/pgvector 和 MinIO 构建，在提供完整 AI 应用闭环的同时，也保留清晰的工程结构，便于学习、二次开发和能力扩展。

## 核心能力

- **统一模型中心**：集中管理 OpenAI-compatible、百炼等模型供应商，并分别配置对话、Embedding 和 Rerank 模型。每个模型配置都可以独立启停和执行连接测试，便于在不同业务场景中切换模型能力。
- **通用知识库构建**：支持 Markdown、TXT、PDF、DOCX 文档导入，通过“上传文件、参数设置、数据预览、确认上传”四步完成知识入库。原始文件保存在 MinIO，文档状态、分片信息和向量索引统一保存在 PostgreSQL。
- **可配置的数据处理**：支持 Markdown 段落分块、按长度分块和按自定义分隔符分块，也支持分块存储与问答提取两种处理方式。正式入库前可以预览分片正文、标题路径、页码和来源信息，避免错误数据直接进入知识索引。
- **可追溯的 RAG 检索**：支持语义检索、关键词检索和混合检索，使用 PostgreSQL/pgvector 完成向量存储与相似度查询。回答中的引用按文件归并，并可继续查看命中的具体分片、文档位置和原文内容。
- **对话 Agent 开发**：采用左侧配置、右侧调试预览的工作方式，可以设置模型、系统提示词、知识库和检索参数。调试过程支持多轮会话、SSE 流式回答、阶段 Loading、停止、重新生成、运行耗时和完整运行详情。
- **可视化工作流 Agent**：通过工作流画布编排开始、知识检索、大模型和回复等节点，保存独立草稿并进行调试，为条件判断、工具调用和多步骤业务处理提供扩展基础。
- **从调试到正式发布**：Agent 草稿与已发布版本严格隔离，修改配置不会直接影响线上会话。发布后可以在门户中创建多个正式对话，也可以通过公开聊天页面或开放 API 接入外部应用。
- **运行过程透明可查**：记录运行节点、执行状态、耗时、请求标识和脱敏摘要，回答引用可以追溯到知识库文件及具体分片。系统不会向前端暴露模型密钥、完整系统提示词或隐藏思维链。
- **智能体编排与工具调用**：支持多知识库权重与过滤、意图路由、知识未命中策略，以及内置、HTTP 和业务 API 工具。高风险工具可以要求人工确认，调用结果和脱敏审计记录可追踪。
- **多渠道发布与嵌入**：统一管理 Web、H5、嵌入组件、开放 API 和官方消息渠道，支持匿名、轻量身份、API Key、签名回调、固定发布版本及渠道级知识库范围。
- **开放平台接入**：提供平台级 API Key、Scope、资源范围、IP 白名单、额度、幂等、访问日志和 Webhook，支持 Agent JSON/SSE 调用与知识库开放接口。
- **质量运营与人工客服**：提供问答统计、用户反馈、评测样本集、规则/LLM/人工评测、质量优化任务，以及机器人转人工、接管、回复、备注和服务记录。
- **统一运维与数据治理**：集中查看并取消运行任务，配置 MinerU、ASR、TTS 等外部服务，执行 MinIO 一致性扫描、审批清理、冷存储归档和选择恢复。

## 产品演示

### 创建 Agent

支持创建对话 Agent 和工作流 Agent，按应用类型进入对应的配置和调试流程。

<img src="docs/images/demo/01-agent-create.png" alt="创建 Agent" width="960">

### 知识库

知识库提供数据集管理、文档导入、处理状态和检索验证能力。

<img src="docs/images/demo/02-knowledge-datasets.png" alt="知识库数据集列表" width="960">

### 文档导入参数

导入文档时可以选择处理方式，并配置 Markdown 段落、按长度或自定义分隔符分块策略。

<img src="docs/images/demo/03-knowledge-import-parameters.png" alt="知识库文档导入参数" width="960">

### 模型配置

在账号模块统一维护模型供应商、对话模型和 Embedding 模型配置。

<img src="docs/images/demo/04-model-config.png" alt="模型配置" width="960">

### 工作流 Agent

工作流 Agent 使用可视化画布编排节点、连接和运行逻辑。

<img src="docs/images/demo/05-workflow-agent.png" alt="工作流 Agent 编排" width="960">

### 对话 Agent 调试

对话 Agent 采用左侧配置、右侧实时调试预览的布局，支持 SSE 流式回答、思考过程、运行详情和引用来源。

<img src="docs/images/demo/06-conversation-agent-debug.png" alt="对话 Agent 调试预览" width="960">

### 门户正式对话

门户支持基于已发布 Agent 创建正式会话，并展示执行节点、知识库引用、运行耗时和完整运行详情。

<img src="docs/images/demo/08-portal-conversation.png" alt="门户正式对话与运行详情" width="960">

### 知识库数据预览

数据预览展示文档解析结果、标题路径、分片内容和来源信息，便于在正式入库前检查数据质量。

<img src="docs/images/demo/07-knowledge-preview.png" alt="知识库数据预览" width="960">

### 问答统计

运营中心支持按时间、Agent、渠道和知识库筛选问答数据，并汇总运行状态、知识命中、模型调用、平均耗时和用户反馈等指标。

<img src="docs/images/demo/09-operations-statistics.png" alt="运营中心问答统计" width="960">

## 产品闭环

HaozGPT 将模型、知识库和业务应用组织成一条可验证的链路：

```text
模型配置 → 知识库导入 → Agent 编排与调试 → 发布渠道/API → 反馈与评测 → 运维治理
```

登录后平台提供五个一级入口：

| 入口 | 用途 |
|---|---|
| 门户 | 选择已发布 Agent，创建多个正式会话并连续问答 |
| 工作台 | 创建 Agent，维护配置、工具、技能、渠道、草稿调试和发布版本 |
| 知识库 | 上传文档、观察处理状态、测试检索和维护知识库设置 |
| 运营 | 查看问答统计，处理反馈、评测、质量任务和人工客服 |
| 账号 | 配置模型、开放平台、外部服务、运行任务、存储治理和归档恢复 |

## 架构

```mermaid
flowchart LR
    Browser["浏览器"] --> Web["Vue 3 / Nginx"]
    Web --> Server["Spring Boot 4"]
    Server --> PostgreSQL["PostgreSQL 17 / pgvector"]
    Server --> MinIO["MinIO"]
    Server --> Models["OpenAI-compatible / 百炼"]
    Server --> Services["MinerU / ASR / TTS / 渠道与 Webhook"]
```

- 前端：Vue 3、TypeScript、Vite、Pinia、Vue Flow。
- 后端：Java 21、Spring Boot 4、Maven 多模块单体。
- 数据：PostgreSQL 保存业务数据与向量，Flyway 管理迁移。
- 文件：MinIO 保存知识库原始文档。
- 认证：Sa-Token 单管理员 Cookie 会话，不依赖 Redis。
- 文档：开发环境提供 springdoc、Swagger UI 和 Knife4j，生产环境默认关闭。

## 项目结构

```text
haoz-gpt/
├── haozgpt-web/                 # Vue 3 前端和 Nginx 镜像
│   ├── src/                     # 页面、组件、路由和接口调用
│   ├── tests/e2e/               # Playwright 端到端验收
│   └── Dockerfile
├── haozgpt-server/              # Spring Boot Maven 多模块后端
│   ├── haozgpt-bom/             # 依赖版本管理
│   ├── haozgpt-components/      # 技术组件与业务组件
│   ├── haozgpt-modules/         # 认证、知识库、Agent 等业务模块
│   └── haozgpt-boot/            # 应用启动模块
├── db/migration/                # Flyway 数据库迁移 SQL
├── docs/                        # 部署、运维和产品资料
│   └── images/demo/             # README 产品演示截图
├── scripts/                     # 启动、验证、回归和安全扫描脚本
├── docker-compose.yml           # 本地和单机部署编排
└── README.md
```

后端业务模块按限界上下文组织，每个模块内部采用 `controller`、`service`、`domain`、`repository` 等职责目录；向量相似度查询使用 PostgreSQL/pgvector 原生 SQL，业务增删改查复用 MyBatis-Plus。

## 环境要求

- Docker Engine 24+。
- Docker Compose v2。
- Git。
- 可用端口：`8080`、`8081`、`5432`、`9000`、`9001`。
- 至少一个可用的 OpenAI-compatible 或百炼模型服务。
- 一个可用的 Embedding 模型，且向量维度与 `HAOZGPT_VECTOR_DIMENSION` 一致。
- 建议 4 核 CPU、8 GB 内存和 20 GB 可用磁盘用于本地体验。

源码开发还需要：

- Java 21。
- Node.js 22.12+ 或 24+，以及 npm。
- PostgreSQL/pgvector 与 MinIO；也可以直接使用 Compose 提供的服务。

## 快速启动

### 1. 配置环境变量

在仓库根目录创建仅供本机使用的 `.env`：

```dotenv
HAOZGPT_DB_PASSWORD=<数据库强密码>
HAOZGPT_STORAGE_ACCESS_KEY=<MinIO 管理账号>
HAOZGPT_STORAGE_SECRET_KEY=<MinIO 强密码>
HAOZGPT_MASTER_KEY=<Base64 编码的 32 字节随机值>
HAOZGPT_ADMIN_PASSWORD=<管理员强密码，至少 12 位>
HAOZGPT_COOKIE_SECURE=false
```

主密钥可使用 `openssl rand -base64 32` 生成。`.env` 已被 Git 忽略，不要将真实密钥写入源码、Compose 文件或 issue。

### 2. 启动服务

```bash
docker compose up -d --build
docker compose ps
```

服务就绪后访问：

- 管理前端：`http://localhost:8080`
- 后端健康检查：`http://localhost:8081/actuator/health/readiness`
- MinIO 控制台：`http://localhost:9001`

首次启动会创建 `haozgpt-knowledge` 和 `haozgpt-archive` Bucket，并在数据库为空时使用用户名 `admin` 和 `.env` 中的管理员密码初始化账号。

### 3. 完成首次闭环

1. 在“账号 → 模型配置”添加对话模型和 Embedding 模型，并分别执行连接测试。
2. 在“知识库”创建知识库，依次完成上传文件、参数设置、数据预览和确认上传。
3. 在“工作台”创建对话 Agent，绑定模型和知识库，在右侧调试预览发送问题。
4. 检查 SSE 增量回答、引用来源、运行过程和运行详情，然后保存并发布。
5. 回到“门户”选择已发布 Agent，新建正式会话验证发布版本。
6. 按需在“工作台 → 渠道”和“账号 → 开放平台”创建外部接入，并在“运营”中查看统计、反馈和运行质量。

## 配置项

| 环境变量 | 必填 | 默认值 | 说明 |
|---|---:|---|---|
| `HAOZGPT_DB_PASSWORD` | 是 | 无 | PostgreSQL 密码 |
| `HAOZGPT_STORAGE_ACCESS_KEY` | 是 | 无 | MinIO 管理账号 |
| `HAOZGPT_STORAGE_SECRET_KEY` | 是 | 无 | MinIO 管理密码 |
| `HAOZGPT_MASTER_KEY` | 是 | 无 | Base64 编码的 32 字节主密钥 |
| `HAOZGPT_ADMIN_PASSWORD` | 是 | 无 | 首次初始化管理员密码 |
| `HAOZGPT_ADMIN_USERNAME` | 否 | `admin` | 首次初始化管理员用户名 |
| `HAOZGPT_PUBLIC_ORIGIN` | 否 | `http://localhost:8080` | 管理前端精确 Origin |
| `HAOZGPT_STORAGE_BUCKET` | 否 | `haozgpt-knowledge` | 原始文档 Bucket |
| `HAOZGPT_ARCHIVE_BUCKET` | 否 | `haozgpt-archive` | 冷存储归档 Bucket |
| `HAOZGPT_ARCHIVE_WORKER_ENABLED` | 否 | `false` | 是否启用归档、清理和恢复 Worker |
| `HAOZGPT_VECTOR_DIMENSION` | 否 | `1024` | 首次迁移前确定的向量维度 |
| `HAOZGPT_WEB_PORT` | 否 | `8080` | 管理前端端口 |
| `HAOZGPT_BACKEND_PORT` | 否 | `8081` | 本机后端诊断端口 |
| `HAOZGPT_COOKIE_SECURE` | 否 | `true` | 仅本地 HTTP 调试显式设为 `false` |

`HAOZGPT_VECTOR_DIMENSION` 只允许在全新数据库首次迁移前设置。数据库已经迁移后如需改变维度，应使用新迁移并重建全部知识索引，不能只修改环境变量。

`HAOZGPT_ARCHIVE_BUCKET` 与 `HAOZGPT_ARCHIVE_WORKER_ENABLED` 分别控制冷存储位置初始化和归档 Worker。Worker 默认关闭；先在“账号 → 归档恢复”完成策略预览和隔离数据演练，再由运维人员显式开启。启用的定时策略按 UTC Cron 调度，进入热数据清理或恢复阶段后不可取消。

## 平台使用

### 对话 Agent

在“工作台 → 创建 Agent”选择对话 Agent，左侧配置模型、系统提示词、知识库和检索参数，右侧进行真实连续对话。调试对话使用当前草稿，通过 SSE 增量返回回答；正式门户对话只使用已发布版本。

回答完成后可以查看引用文件、文档内分片、标题路径、PDF 页码和运行详情。系统不会展示模型密钥、完整系统提示词或隐藏思维链。

### 工作流 Agent

工作流 Agent 使用可视化画布编排节点、连接和运行逻辑，适合条件判断、工具调用和多步骤处理。

### 智能体编排与工具

对话 Agent 可以绑定多个知识库，配置召回权重、优先级、过滤条件、意图路由和知识未命中策略。工具管理支持内置、HTTP 和业务 API 三类工具；凭证只通过服务端加密字段保存，普通请求头不能携带 Authorization、API Key、Token、Cookie 等敏感信息。

高风险工具可以按每次调用要求人工确认。运行详情和工具审计记录调用状态、耗时及脱敏输入输出，不保存明文凭证。

### 知识库

知识库导入采用四步流程：

1. **上传文件**：暂存一份或多份 MD、TXT、PDF 或 DOCX 文件。
2. **参数设置**：选择“分块存储”或“问答与提取”，再选择段落、长度或指定分隔符分块。
3. **数据预览**：核对分片、问答对、标题路径、页码和原文来源。
4. **确认上传**：进入正式文档和索引处理队列，支持幂等重试。

### 正式发布

1. 点击“保存并发布”，或进入“发布管理”发布不可变版本。
2. 在“工作台 → 渠道”创建 Web、H5、嵌入、开放 API 或官方消息渠道，并配置访问策略、发布版本和知识库范围。
3. 在“账号 → 开放平台”创建平台级 API Key，配置 Scope、资源范围、IP 白名单、额度和有效期。
4. 回到“门户”创建正式会话，或使用公开页面、嵌入组件和开放 API 验证外部访问。

草稿调试不会影响线上版本。门户中的旧会话固定使用创建时的发布版本，新草稿只有显式发布后才会被新会话使用。公开聊天使用 `/chat/{agentId}`，开放 API 使用“账号 → 开放平台”创建的平台级 API Key 调用。

公开渠道支持 `/c/{channelKey}`，嵌入组件使用 `/embed/{channelKey}`。开放 API 统一使用 `/api/open/v1` 和平台级 Bearer API Key，详细 Scope、幂等、SSE、Webhook 与示例见 [开放平台接入](docs/open-api.md)。

企业微信、钉钉、微信公众号、小程序以及 MinerU、ASR、TTS 需要使用方提供合法账号、回调域名和凭证；仓库内模拟契约测试不代表已完成真实平台联调。

### 运营与人工客服

“运营”入口提供问答统计、反馈处理、评测样本集、评测运行、质量任务和人工客服工作台。评测支持规则、LLM 和人工评分；低质量回答可以转换为样本或质量任务，并通过复测记录处理结果。

会话进入人工服务后，客服可以接管、发送人工回复、记录备注、释放或结束服务。等待和人工状态下不会继续创建机器人运行。

### 运维与数据治理

“账号”中的运行任务、外部服务、存储治理和归档恢复用于平台运维。管理员可以查看 Agent、知识处理、Webhook、评测和治理任务，幂等取消仍处于可取消阶段的任务。

存储一致性扫描只诊断缺失和孤儿对象，不自动删除；孤儿清理必须经过申请、审批和保留期。归档只有在冷存储对象及清单校验成功后才清理热数据，恢复支持整批或选择资源并拒绝覆盖内容冲突的主键。

## 生产部署建议

生产环境建议使用受信任的 HTTPS 反向代理暴露前端，应用、数据库和对象存储保持内网访问：

```mermaid
flowchart LR
    User["用户"] --> Proxy["HTTPS 反向代理"]
    Proxy --> Frontend["HaozGPT Web / Nginx"]
    Frontend --> Backend["Spring Boot"]
    Backend --> Database["PostgreSQL + pgvector"]
    Backend --> Storage["MinIO"]
    Backend --> Provider["模型服务"]
```

- **域名和 Cookie**：设置 `HAOZGPT_PUBLIC_ORIGIN=https://gpt.example.com` 和 `HAOZGPT_COOKIE_SECURE=true`，代理保留 `Host`、`X-Forwarded-For`、`X-Forwarded-Proto`。
- **SSE 代理**：对 SSE 接口关闭响应缓冲并提高读取超时，否则流式回答可能被代理攒成一次性响应。
- **网络暴露**：不要将 PostgreSQL、MinIO API、MinIO 控制台或后端诊断端口直接暴露到公网。
- **密钥管理**：生产密钥放入 `.env`、部署平台 Secret 或专用密钥管理系统，不写入仓库、镜像和日志。
- **接口文档**：生产 Compose 默认关闭 Swagger UI、OpenAPI 和 Knife4j；需要开启时只允许受信任运维网络访问。
- **数据备份**：同时备份 PostgreSQL 业务数据和 MinIO 原始文档。只备份数据库无法完整恢复知识库。
- **归档恢复**：同时备份归档 Bucket；只有冷存储对象和清单校验成功后才允许清理热数据。已验证清单的失败批次可修复性恢复，选择恢复会优先补齐父记录，遇到主键内容冲突时停止且不覆盖现有数据。
- **向量维度**：首次迁移前固定 `HAOZGPT_VECTOR_DIMENSION`。变更维度需要新增迁移并重建全部知识索引。
- **升级回滚**：升级前先备份并确认 Flyway 迁移兼容性；不要在数据库已前进迁移后直接回滚旧应用镜像。
- **运行监控**：配置 `/healthz`、`/actuator/health/liveness` 和 `/actuator/health/readiness` 监控，并限制容器 CPU、内存和日志磁盘占用。

更完整的部署、升级、数据保留和运维说明见 [部署与运维](docs/deployment.md)。

## 本地开发

前端：

```bash
cd haozgpt-web
npm ci
npm run dev
```

后端需要 PostgreSQL 和 MinIO 配置：

```bash
cd haozgpt-server
./mvnw spring-boot:run -pl haozgpt-boot -am
```

本地源码开发环境可访问 `/swagger-ui.html` 和 `/doc.html`。

## 验证

完整质量门禁：

```bash
./scripts/verify-all.sh
```

该脚本覆盖工程结构、部署配置、敏感信息扫描、后端测试与 Checkstyle、Flyway 全新库和分段升级、前端测试、类型检查、生产构建、Playwright 模拟闭环及 Compose 全栈验证。

只运行 Playwright 模拟服务闭环：

```bash
./scripts/verify-e2e.sh
```

只运行 Compose 健康检查、MinIO 重启持久化和真实全栈闭环：

```bash
./scripts/verify-compose.sh
```

## 版本迭代

> 当前仍为开发快照，尚未创建正式发布 Tag。

| 日期 | 版本/里程碑 | 主要变化 |
|---|---|---|
| 2026-08-25 | `0.1.0-SNAPSHOT` · 智能体运营与运维治理 | 完成 Agent 编排、渠道与开放平台、质量运营、人工客服、统一任务、外部服务、存储治理及归档恢复。 |
| 2026-08-20 | 平台应用闭环 | 完成对话 Agent、知识库导入、引用追踪、运行交互和产品文档。 |
| 2026-08-11 | 平台基础 | 初始化 Vue 3、Spring Boot、PostgreSQL/pgvector、MinIO 与自托管部署基础。 |

## 故障处理

**Compose 提示必填变量缺失**

检查仓库根目录 `.env` 是否包含五个必填变量。不要使用示例占位符启动。

**后端长期处于 unhealthy**

```bash
docker compose logs postgres minio-init backend
docker compose ps
```

优先检查 PostgreSQL 是否就绪、Bucket 初始化是否成功，以及主密钥是否能解码为 32 字节。

**登录后写请求被拒绝**

`HAOZGPT_PUBLIC_ORIGIN` 必须与浏览器地址完全一致。生产 Compose 默认使用 Secure Cookie；仅本地 HTTP 调试时设置 `HAOZGPT_COOKIE_SECURE=false`。

**上传返回 413 或文件过大**

首版单文件上限为 20 MiB，Nginx 请求上限为 25 MiB。请压缩或拆分文档，不要直接调大代理上限绕过服务端校验。

**端口被占用**

在 `.env` 中修改 `HAOZGPT_WEB_PORT`、`HAOZGPT_BACKEND_PORT`、`HAOZGPT_DB_PORT` 或 MinIO 端口变量。修改 `HAOZGPT_WEB_PORT` 时必须同步修改 `HAOZGPT_PUBLIC_ORIGIN`，例如端口 `18080` 对应 `http://localhost:18080`。

**需要完全清空本地数据**

`docker compose down` 会保留数据。只有确认不再需要数据库和文档后，才执行 `docker compose down -v`。

## 贡献

欢迎通过 Issue 或 Pull Request 参与建设。提交代码前请先阅读 [AGENTS.md](AGENTS.md)，并至少执行与改动范围匹配的前端、后端或结构验证脚本。

## 许可证

HaozGPT 使用 [MIT License](LICENSE) 开源。
