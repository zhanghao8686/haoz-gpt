# 部署与运维

## 部署边界

仓库内 Docker Compose 面向单机自托管和体验环境：

- Spring Boot 运行一个实例，并在进程内处理数据库任务。
- PostgreSQL 与 MinIO 使用独立 Docker 卷。
- MinIO 使用单节点模式，不提供高可用和异地容灾。
- Nginx 负责静态资源、同源 API 代理和 SSE 转发。

需要高可用、水平扩容或云托管对象存储时，应在独立部署方案中处理，不直接扩展本 Compose。

## HTTPS

正式环境应在前端容器之前配置受信任的 HTTPS 反向代理，并设置：

```dotenv
HAOZGPT_PUBLIC_ORIGIN=https://gpt.example.com
HAOZGPT_COOKIE_SECURE=true
```

生产 Compose 默认启用 Secure Cookie。只有直接使用本地 HTTP 访问时，才在 `.env` 中显式设置 `HAOZGPT_COOKIE_SECURE=false`；修改 Web 端口或域名时必须同步更新 `HAOZGPT_PUBLIC_ORIGIN`。

代理必须保留 `Host`、`X-Forwarded-For` 和 `X-Forwarded-Proto`，并对 SSE 路径关闭响应缓冲。不要直接将 PostgreSQL、MinIO API 或后端诊断端口暴露到公网。

生产配置默认关闭 OpenAPI、Swagger UI 和 Knife4j。若显式开启，必须在反向代理层限制 `/v3/api-docs/**`、`/swagger-ui/**`、`/swagger-ui.html` 和 `/doc.html`，只允许管理员或受信任运维网络访问。

## 数据保留

`haozgpt-postgres-data` 保存业务数据，`haozgpt-minio-data` 保存原始文档和冷存储归档。普通停止或删除并重建容器都不会删除卷：

```bash
docker compose down
```

升级前至少备份 PostgreSQL、知识 Bucket 和归档 Bucket。只备份数据库不足以恢复知识库原始文档和已清理的历史数据。

## 归档与恢复

Compose 会幂等创建 `HAOZGPT_STORAGE_BUCKET` 和 `HAOZGPT_ARCHIVE_BUCKET`，默认分别为 `haozgpt-knowledge` 与 `haozgpt-archive`。归档 Worker 默认关闭；完成策略预览、隔离数据演练、数据库和归档 Bucket 备份后，再设置：

```dotenv
HAOZGPT_ARCHIVE_WORKER_ENABLED=true
```

归档执行先写入对象和版本化清单，再重新读取并校验哈希与大小，只有校验成功才清理热数据。启用的定时策略按 UTC Cron 执行，使用策略更新时间原子领取，避免多实例重复调度；同一策略已有活动导出批次时不会重入。

导出任务在进入清理阶段前取消会把批次回退为可重新执行的预览状态；清理阶段和恢复阶段不可取消。任务耗尽重试时批次转为失败，但保留已经验证的清单用于修复性恢复。Worker 丢失数据库租约后不得继续清理、恢复或更新任务状态。

恢复前先在“账号 → 归档恢复”检查清单并选择整批或部分资源。系统会先恢复所选资源依赖的父记录，只读取选择闭包中的归档对象；未选择对象损坏不会阻断健康对象恢复。目标主键存在但内容不同时停止且不覆盖。仍被归档子记录引用的会话、Webhook 订阅等父资源不能删除。回滚应用镜像不能撤销已经完成的热数据清理，回滚边界是保留数据库备份和对应归档对象，再通过当前兼容版本执行恢复。

## 升级

```bash
git pull --ff-only
docker compose build backend frontend
docker compose up -d
docker compose ps
```

后端启动时由 Flyway 执行向前迁移。回滚应用镜像前，必须先确认已执行的数据库迁移与旧版本兼容。

向量维度由 `HAOZGPT_VECTOR_DIMENSION` 在全新数据库首次迁移前确定，默认 `1024`。已有数据库不能直接修改该变量；变更维度需要新增迁移并重建知识索引。

## 健康检查

```bash
curl --fail http://localhost:8080/healthz
curl --fail http://localhost:8081/actuator/health/liveness
curl --fail http://localhost:8081/actuator/health/readiness
docker compose ps
```

`readiness` 包含数据库检查；MinIO 的状态由 Compose 独立检查。知识和归档 Bucket 初始化可幂等重跑：

```bash
docker compose run --rm minio-init
```

## 首次使用闭环

服务就绪后，使用 `.env` 中配置的管理员账号登录管理前端，按以下顺序完成首次验证：

1. 在“账号 → 模型配置”添加对话模型和 Embedding 模型，并分别执行连接测试。
2. 在“知识库”创建知识库，点击“导入数据”：
   - 上传文件并暂存；
   - 选择分块存储或问答与提取，以及段落、长度或指定分隔符策略；
   - 在数据预览中核对分片、问答对和原文来源；
   - 确认上传后等待正式文档和索引处理完成。
3. 在“工作台”创建对话 Agent，绑定模型和知识库，在同一页面左侧配置、右侧调试。
4. 在调试回答中检查 SSE 增量内容、引用来源、运行过程和运行详情，再保存并发布。
5. 在“门户”新建正式会话。门户会话与调试会话隔离，并固定使用创建时的发布版本。

对话 Agent 适合常规问答和知识库问答；需要条件判断、工具调用或多步骤编排时，创建工作流 Agent。草稿修改不会自动影响线上版本，必须显式发布后才会被新建门户会话使用。

文档导入、分片、Embedding 和向量索引都在服务端异步处理。原始文件保存在 MinIO，业务状态、分片来源和 pgvector 索引映射保存在 PostgreSQL；在正式索引完成前，系统继续使用旧活动索引。

## 日志

```bash
docker compose logs --tail=200 backend
docker compose logs --tail=200 postgres minio minio-init
```

提交问题前请删除 Cookie、Token、模型 Key、MinIO 凭证、文档正文和完整模型输入输出。
