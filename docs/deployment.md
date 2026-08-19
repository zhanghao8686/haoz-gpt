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

`haozgpt-postgres-data` 保存业务数据，`haozgpt-minio-data` 保存原始文档。普通停止或删除并重建容器都不会删除卷：

```bash
docker compose down
```

升级前至少备份 PostgreSQL 和 MinIO 数据。只备份数据库不足以恢复知识库原始文档。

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

`readiness` 包含数据库检查；MinIO 的状态由 Compose 独立检查。Bucket 初始化可幂等重跑：

```bash
docker compose run --rm minio-init
```

## 日志

```bash
docker compose logs --tail=200 backend
docker compose logs --tail=200 postgres minio minio-init
```

提交问题前请删除 Cookie、Token、模型 Key、MinIO 凭证、文档正文和完整模型输入输出。
