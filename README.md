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

推荐按以下顺序完成一次完整闭环：

1. 在“账号 → 模型配置”添加 OpenAI-compatible 或百炼供应商。
2. 分别创建对话模型、Embedding 模型和可选 Rerank 模型，并执行连接测试。
3. 在“知识库”创建知识库，上传 MD、TXT、PDF 或 DOCX 文档。
4. 等待文档完成解析、分片和索引，再到“检索测试”验证语义、关键词或混合检索。
5. 在“工作台”创建 Agent，绑定对话模型和知识库。
6. 在独立工作流页面编排节点并保存草稿。
7. 在“预览调试”中运行草稿，检查 SSE 流式回答、真实节点状态和知识引用。
8. 在“发布管理”发布不可变版本，可按需创建 API Token。
9. 回到“门户”选择已发布 Agent，新建正式会话并连续提问。
10. 刷新会话确认消息、发布版本和引用仍可恢复，再到“账号 → 使用记录”查看本次运行。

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
