#!/usr/bin/env bash

set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

required_paths=(
  "docker-compose.yml"
  "haozgpt-web/Dockerfile"
  "haozgpt-server/Dockerfile"
  "scripts/verify-all.sh"
  "scripts/verify-e2e.sh"
  "scripts/verify-compose.sh"
  "scripts/scan-secrets.sh"
  "scripts/normalize-npm-lock-registry.mjs"
  "scripts/model-mock.mjs"
  "haozgpt-web/playwright.config.ts"
  "haozgpt-web/tests/e2e/platform-foundation.spec.ts"
  "haozgpt-web/tests/e2e/platform-foundation.compose.spec.ts"
  "haozgpt-web/tests/e2e/agent-platform-operations.spec.ts"
  "README.md"
  "docs/deployment.md"
  "docs/open-api.md"
)

for relative_path in "${required_paths[@]}"; do
  if [[ ! -f "${PROJECT_ROOT}/${relative_path}" ]]; then
    printf '部署检查失败：缺少 %s\n' "${relative_path}" >&2
    exit 1
  fi
done

for script_path in "${PROJECT_ROOT}"/scripts/*.sh; do
  bash -n "${script_path}"
done
node --check "${PROJECT_ROOT}/scripts/model-mock.mjs"

compose_file="${PROJECT_ROOT}/docker-compose.yml"
for service_name in postgres minio minio-init backend frontend; do
  if ! rg -q "^  ${service_name}:" "${compose_file}"; then
    printf '部署检查失败：Compose 缺少 %s 服务\n' "${service_name}" >&2
    exit 1
  fi
done

if ! rg -q '^  model-mock:' "${compose_file}" \
    || ! rg -q 'profiles:.*verify' "${compose_file}"; then
  printf '部署检查失败：Compose 缺少仅用于 verify profile 的模型服务\n' >&2
  exit 1
fi

for volume_name in haozgpt-postgres-data haozgpt-minio-data; do
  if ! rg -q "^  ${volume_name}:" "${compose_file}"; then
    printf '部署检查失败：Compose 缺少 %s 独立卷\n' "${volume_name}" >&2
    exit 1
  fi
done

if [[ "$(rg -c 'healthcheck:' "${compose_file}")" -lt 5 ]]; then
  printf '部署检查失败：前端、后端、PostgreSQL 和 MinIO 必须配置健康检查\n' >&2
  exit 1
fi

if ! rg -q 'haozgpt-knowledge|HAOZGPT_STORAGE_BUCKET' "${compose_file}"; then
  printf '部署检查失败：缺少知识库 Bucket 初始化\n' >&2
  exit 1
fi

if ! rg -q 'haozgpt-archive|HAOZGPT_ARCHIVE_BUCKET' "${compose_file}"; then
  printf '部署检查失败：缺少归档 Bucket 初始化\n' >&2
  exit 1
fi

if ! rg -q 'HAOZGPT_ARCHIVE_WORKER_ENABLED: \$\{HAOZGPT_ARCHIVE_WORKER_ENABLED:-false\}' \
    "${compose_file}"; then
  printf '部署检查失败：归档 Worker 必须默认关闭\n' >&2
  exit 1
fi

if ! rg -q 'worker-enabled: \$\{HAOZGPT_ARCHIVE_WORKER_ENABLED:false\}' \
    "${PROJECT_ROOT}/haozgpt-server/haozgpt-boot/src/main/resources/application.yml"; then
  printf '部署检查失败：应用配置缺少归档 Worker 环境变量映射\n' >&2
  exit 1
fi

if ! rg -q 'SA_TOKEN_COOKIE_SECURE: \$\{HAOZGPT_COOKIE_SECURE:-true\}' "${compose_file}"; then
  printf '部署检查失败：生产 Compose 的会话 Cookie 必须默认启用 Secure\n' >&2
  exit 1
fi

if ! rg -q 'actions/upload-artifact@v4' "${PROJECT_ROOT}/.github/workflows/verify.yml"; then
  printf '部署检查失败：CI 缺少 Playwright 失败产物上传\n' >&2
  exit 1
fi

for section_name in 架构 快速启动 配置 使用 故障处理; do
  if ! rg -q "^## .*${section_name}" "${PROJECT_ROOT}/README.md"; then
    printf '部署检查失败：README 缺少“%s”章节\n' "${section_name}" >&2
    exit 1
  fi
done

if ! rg -q 'HAOZGPT_WEB_PORT.*HAOZGPT_PUBLIC_ORIGIN' "${PROJECT_ROOT}/README.md"; then
  printf '部署检查失败：README 未说明 Web 端口与管理 Origin 必须同步\n' >&2
  exit 1
fi

if ! rg -q '反向代理层限制.*v3/api-docs.*swagger-ui.*doc.html' \
    "${PROJECT_ROOT}/docs/deployment.md"; then
  printf '部署检查失败：部署文档未说明生产文档显式开启后的访问控制\n' >&2
  exit 1
fi

if ! rg -q 'HAOZGPT_ARCHIVE_BUCKET.*HAOZGPT_ARCHIVE_WORKER_ENABLED' \
    "${PROJECT_ROOT}/README.md"; then
  printf '部署检查失败：README 未说明归档 Bucket 与 Worker 开关\n' >&2
  exit 1
fi

if ! rg -q '归档 Worker.*默认关闭' "${PROJECT_ROOT}/docs/deployment.md"; then
  printf '部署检查失败：部署文档未说明归档 Worker 默认关闭\n' >&2
  exit 1
fi

if ! rg -q '/api/admin/v1/operations/archive-policies' \
    "${PROJECT_ROOT}/docs/open-api.md"; then
  printf '部署检查失败：接口文档缺少归档治理入口\n' >&2
  exit 1
fi

if command -v docker >/dev/null 2>&1 && docker compose version >/dev/null 2>&1; then
  HAOZGPT_DB_PASSWORD=deployment-check-password \
  HAOZGPT_STORAGE_ACCESS_KEY=deployment-check-user \
  HAOZGPT_STORAGE_SECRET_KEY=deployment-check-secret \
  HAOZGPT_MASTER_KEY=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY= \
  HAOZGPT_ADMIN_PASSWORD=deployment-check-password \
    docker compose --project-directory "${PROJECT_ROOT}" \
      -f "${compose_file}" config --quiet
fi

printf '部署结构与 Compose 配置检查通过\n'
