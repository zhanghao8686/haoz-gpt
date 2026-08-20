# HaozGPT

HaozGPT 是一个开源、自托管的 AI Agent 应用开发平台，集知识库问答、可视化工作流、Agent 编排、工具调用和技能扩展于一体。项目使用 Vue 3 与 Spring Boot 4 构建，适合学习、二次开发和单机自托管。

## 架构

```mermaid
flowchart LR
    Browser["浏览器"] --> Web["Vue 3 / Nginx"]
    Web --> Server["Spring Boot 4"]
    Server --> PostgreSQL["PostgreSQL 17 / pgvector"]
    Server --> MinIO["MinIO"]
    Server --> Models["OpenAI-compatible / 百炼"]
```

- 前端：Vue 3、TypeScript、Vite、Pinia、Vue Flow。
- 后端：Java 21、Spring Boot 4、Maven 多模块单体。
- 数据：PostgreSQL 保存业务数据与向量，Flyway 管理迁移。
- 文件：MinIO 保存知识库原始文档。
- 认证：Sa-Token 单管理员 Cookie 会话，不依赖 Redis。
- 文档：开发环境提供 springdoc、Swagger UI 和 Knife4j，生产环境默认关闭。

核心目录：

```bash
haozgpt-web/       Vue 前端与 Nginx 镜像
haozgpt-server/    Spring Boot Maven 多模块后端
db/migration/      Flyway 迁移 SQL
scripts/           本地与 CI 验证脚本
docs/              部署和运维文档
```

## 快速启动

要求：

- Docker Engine 24+。
- Docker Compose v2。
- 可用端口：`8080`、`8081`、`5432`、`9000`、`9001`。

在仓库根目录创建仅供本机使用的 `.env`，至少配置：

```dotenv
HAOZGPT_DB_PASSWORD=<数据库强密码>
HAOZGPT_STORAGE_ACCESS_KEY=<MinIO 管理账号>
HAOZGPT_STORAGE_SECRET_KEY=<MinIO 强密码>
HAOZGPT_MASTER_KEY=<Base64 编码的 32 字节随机值>
HAOZGPT_ADMIN_PASSWORD=<管理员强密码，至少 12 位>
HAOZGPT_COOKIE_SECURE=false
```

主密钥可使用 `openssl rand -base64 32` 生成。`.env` 已被 Git 忽略，不要将真实密钥写入源码、Compose 文件或 issue。

启动服务：

```bash
docker compose up -d --build
docker compose ps
```

服务就绪后访问：

- 管理前端：`http://localhost:8080`
- 后端健康检查：`http://localhost:8081/actuator/health/readiness`
- MinIO 控制台：`http://localhost:9001`

首次启动会创建 `haozgpt-knowledge` Bucket，并在数据库为空时使用用户名 `admin` 和 `.env` 中的管理员密码初始化账号。

## 配置

| 环境变量 | 必填 | 默认值 | 说明 |
|---|---:|---|---|
| `HAOZGPT_DB_PASSWORD` | 是 | 无 | PostgreSQL 密码 |
| `HAOZGPT_STORAGE_ACCESS_KEY` | 是 | 无 | MinIO 根账号 |
| `HAOZGPT_STORAGE_SECRET_KEY` | 是 | 无 | MinIO 根密码 |
| `HAOZGPT_MASTER_KEY` | 是 | 无 | Base64 编码的 32 字节主密钥 |
| `HAOZGPT_ADMIN_PASSWORD` | 是 | 无 | 首次初始化管理员密码 |
| `HAOZGPT_ADMIN_USERNAME` | 否 | `admin` | 首次初始化管理员用户名 |
| `HAOZGPT_PUBLIC_ORIGIN` | 否 | `http://localhost:8080` | 管理前端精确 Origin |
| `HAOZGPT_STORAGE_BUCKET` | 否 | `haozgpt-knowledge` | 原始文档 Bucket |
| `HAOZGPT_VECTOR_DIMENSION` | 否 | `1024` | 首次迁移前确定的向量维度 |
| `HAOZGPT_WEB_PORT` | 否 | `8080` | 管理前端端口 |
| `HAOZGPT_BACKEND_PORT` | 否 | `8081` | 本机后端诊断端口 |
| `HAOZGPT_COOKIE_SECURE` | 否 | `true` | 仅本地 HTTP 调试显式设为 `false` |

更多生产部署、数据保留和升级说明见 [部署与运维](docs/deployment.md)。

`HAOZGPT_VECTOR_DIMENSION` 只允许在全新数据库首次迁移前设置。数据库已经迁移后如需改变维度，应使用新迁移并重建全部知识索引，不能只修改环境变量。

## 平台使用

登录后平台提供四个一级入口：

| 入口 | 用途 |
|---|---|
| 门户 | 选择已发布 Agent，创建多个正式会话并连续问答 |
| 工作台 | 创建 Agent，维护基础配置、工作流、草稿调试和发布版本 |
| 知识库 | 上传文档、观察处理状态、测试检索和维护知识库设置 |
| 账号 | 编辑个人展示名、配置模型、查看使用记录和退出 |

### 首次配置

1. 在“账号 → 模型配置”添加 OpenAI-compatible 或百炼供应商。
2. 分别创建对话模型、Embedding 模型和可选 Rerank 模型，并执行连接测试。
3. 在“知识库”创建知识库，点击“导入数据”进入四步导入向导：
   - **上传文件**：暂存一份或多份 MD、TXT、PDF 或 DOCX 文件。
   - **参数设置**：选择“分块存储”或“问答与提取”，再选择段落、长度或指定分隔符分块。
   - **数据预览**：等待服务端解析，核对分片、问答对、标题路径、页码和原文来源。
   - **确认上传**：确认预览后进入正式文档和索引处理队列；确认请求支持幂等重试。
4. 等待文档完成解析、分片和索引，再到“检索测试”验证语义、关键词或混合检索。

### 创建与发布 Agent

在“工作台 → 创建 Agent”先选择类型：

- **对话 Agent**：适合大模型问答和知识库问答。创建后进入配置与调试页面，左侧配置模型、提示词、知识库和检索参数，右侧直接进行真实连续对话。
- **工作流 Agent**：适合多步骤处理、条件判断、工具调用和技能编排，继续使用工作流画布。

对话 Agent 的推荐闭环：

1. 保存模型、系统提示词和知识库配置；未保存修改会显示在顶部状态。
2. 在右侧调试预览发送问题。系统使用当前草稿通过 SSE 增量返回回答，支持多轮、停止、重试和重置调试会话。
3. 点击回答中的引用，查看文档名称、标题路径、PDF 页码、文档内分片序号和命中内容。
4. 打开“运行详情”查看真实检索和模型节点的状态、耗时及脱敏摘要；不会展示模型密钥、系统提示词或隐藏思维链。
5. 点击“保存并发布”，或进入“发布管理”发布不可变版本，并按需创建开放 API Token。

正式使用：

1. 回到“门户”，选择已发布的 Agent，点击“新建对话”。
2. 门户支持创建多个正式会话；每个会话固定使用创建时的发布版本。
3. 正式对话同样支持 SSE 流式回答、引用来源、运行过程和运行详情。
4. 刷新页面确认会话、消息和引用仍可恢复，再到“账号 → 使用记录”查看本次运行。

草稿调试不会影响线上版本。门户中的旧会话固定使用创建时的发布版本，新草稿只有显式发布后才会被新会话使用。

公开聊天使用 `/chat/{agentId}`，不显示管理导航；开放 API 使用发布管理页面生成的一次性 Token 调用。

生产 Compose 默认关闭 OpenAPI 页面。本地源码开发环境可访问 `/swagger-ui.html` 和 `/doc.html`。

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

完整质量门禁：

```bash
./scripts/verify-all.sh
```

该命令依次检查工程与部署结构、敏感信息、前端测试与构建、后端测试与构建、Playwright 快速回归，以及真实 Compose 下的登录、模型、知识导入、调试、发布、开放 API 和 MinIO 容器重建持久化。Compose 验证使用隔离的临时项目与数据卷，结束后自动清理。

只运行前端模拟服务闭环：

```bash
cd haozgpt-web
npm run test:e2e -- platform-foundation.spec.ts
```

需要本地 Compose 服务已经启动，并明确启用验收开关时运行真实服务闭环：

```bash
HAOZGPT_E2E_FULLSTACK=true \
HAOZGPT_E2E_BASE_URL=http://localhost:8080 \
npm run test:e2e -- platform-foundation.compose.spec.ts
```

Compose 验收使用测试模型服务和动态返回的资源标识，不在测试文件中写入真实模型密钥、固定业务主键或生产后门。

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
