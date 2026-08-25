#!/usr/bin/env bash

set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PROJECT_NAME="haozgpt-verify-${RANDOM}-${$}"
PERSISTENCE_MARKER="haozgpt-minio-persistence-${PROJECT_NAME}"
ARCHIVE_PERSISTENCE_MARKER="haozgpt-archive-persistence-${PROJECT_NAME}"

export HAOZGPT_DB_PASSWORD="verify-database-password"
export HAOZGPT_STORAGE_ACCESS_KEY="verify-minio-user"
export HAOZGPT_STORAGE_SECRET_KEY="verify-minio-secret-password"
export HAOZGPT_ARCHIVE_BUCKET="haozgpt-archive"
export HAOZGPT_ARCHIVE_WORKER_ENABLED=false
export HAOZGPT_MASTER_KEY="MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY="
export HAOZGPT_ADMIN_PASSWORD="verify-administrator-password"
export HAOZGPT_VECTOR_DIMENSION=3
export HAOZGPT_COOKIE_SECURE=false
export HAOZGPT_DB_PORT=0
export HAOZGPT_MINIO_PORT=0
export HAOZGPT_MINIO_CONSOLE_PORT=0
export HAOZGPT_BACKEND_PORT=0
export HAOZGPT_WEB_PORT="$(
  node -e "
    const server = require('node:net').createServer()
    server.listen(0, '127.0.0.1', () => {
      console.log(server.address().port)
      server.close()
    })
  "
)"
export HAOZGPT_PUBLIC_ORIGIN="http://127.0.0.1:${HAOZGPT_WEB_PORT}"

compose() {
  docker compose \
    --profile verify \
    --project-name "${PROJECT_NAME}" \
    --project-directory "${PROJECT_ROOT}" \
    -f "${PROJECT_ROOT}/docker-compose.yml" \
    "$@"
}

cleanup() {
  compose down --volumes --remove-orphans >/dev/null 2>&1 || true
}
trap cleanup EXIT

compose up -d --build --wait
compose exec -T frontend wget -q -O - http://127.0.0.1/healthz | rg -q '^ok$'
compose exec -T backend curl --fail --silent \
  http://127.0.0.1:8080/actuator/health/readiness | rg -q '"status":"UP"'
compose exec -T model-mock node -e \
  "fetch('http://127.0.0.1:8080/healthz').then(r=>{if(!r.ok)process.exit(1)})"

compose run --rm --entrypoint /bin/sh minio-init -c "
  mc alias set local http://minio:9000 \"\${MINIO_ROOT_USER}\" \"\${MINIO_ROOT_PASSWORD}\" >/dev/null
  printf '%s' '${PERSISTENCE_MARKER}' | mc pipe \"local/\${HAOZGPT_STORAGE_BUCKET}/verification/persistence.txt\" >/dev/null
  printf '%s' '${ARCHIVE_PERSISTENCE_MARKER}' | mc pipe \"local/\${HAOZGPT_ARCHIVE_BUCKET}/verification/persistence.txt\" >/dev/null
"

compose rm -sf minio
compose up -d --wait minio

compose run --rm --entrypoint /bin/sh minio-init -c "
  mc alias set local http://minio:9000 \"\${MINIO_ROOT_USER}\" \"\${MINIO_ROOT_PASSWORD}\" >/dev/null
  test \"\$(mc cat \"local/\${HAOZGPT_STORAGE_BUCKET}/verification/persistence.txt\")\" = '${PERSISTENCE_MARKER}'
  test \"\$(mc cat \"local/\${HAOZGPT_ARCHIVE_BUCKET}/verification/persistence.txt\")\" = '${ARCHIVE_PERSISTENCE_MARKER}'
"

HAOZGPT_E2E_FULLSTACK=true \
HAOZGPT_E2E_BASE_URL="${HAOZGPT_PUBLIC_ORIGIN}" \
HAOZGPT_E2E_OUTPUT_DIR="${PROJECT_ROOT}/haozgpt-web/output/playwright/compose-results" \
  "${PROJECT_ROOT}/scripts/verify-e2e.sh" --grep '@compose'

DELETED_DOCUMENT="$(
  compose exec -T postgres psql \
    -U "${HAOZGPT_DB_USERNAME:-haozgpt}" \
    -d "${HAOZGPT_DB_NAME:-haozgpt}" \
    -Atc "
      SELECT id || '|' || knowledge_base_id || '|' || object_key
      FROM knowledge_document
      WHERE file_name = 'acceptance.md'
        AND processing_status = 'DELETED'
      ORDER BY id DESC
      LIMIT 1
    "
)"
IFS='|' read -r DELETED_DOCUMENT_ID DELETED_KNOWLEDGE_BASE_ID DELETED_OBJECT_KEY \
  <<< "${DELETED_DOCUMENT}"
test -n "${DELETED_DOCUMENT_ID}"
test "$(
  compose exec -T postgres psql \
    -U "${HAOZGPT_DB_USERNAME:-haozgpt}" \
    -d "${HAOZGPT_DB_NAME:-haozgpt}" \
    -Atc "SELECT count(*) FROM knowledge_chunk WHERE document_id = ${DELETED_DOCUMENT_ID}"
)" = "0"
test "$(
  compose exec -T postgres psql \
    -U "${HAOZGPT_DB_USERNAME:-haozgpt}" \
    -d "${HAOZGPT_DB_NAME:-haozgpt}" \
    -Atc "
      SELECT count(*)
      FROM vector_record
      WHERE namespace = 'KNOWLEDGE'
        AND scope_id = ${DELETED_KNOWLEDGE_BASE_ID}
    "
)" = "0"
compose run --rm --entrypoint /bin/sh minio-init -c "
  mc alias set local http://minio:9000 \"\${MINIO_ROOT_USER}\" \"\${MINIO_ROOT_PASSWORD}\" >/dev/null
  ! mc stat \"local/\${HAOZGPT_STORAGE_BUCKET}/${DELETED_OBJECT_KEY}\" >/dev/null 2>&1
"

printf 'Compose 健康检查、MinIO 持久化、真实全栈 E2E 与文档清理验证通过\n'
