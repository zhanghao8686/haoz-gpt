#!/usr/bin/env bash

set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TEMP_ROOT="$(mktemp -d "${TMPDIR:-/tmp}/haozgpt-web-verify.XXXXXX")"
trap 'rm -rf "${TEMP_ROOT}"' EXIT

tar \
  --exclude='./haozgpt-web/node_modules' \
  --exclude='./haozgpt-web/dist' \
  --exclude='./haozgpt-web/coverage' \
  -C "${PROJECT_ROOT}" \
  -cf - haozgpt-web docs | tar -C "${TEMP_ROOT}" -xf -

node "${PROJECT_ROOT}/scripts/normalize-npm-lock-registry.mjs" \
  "${PROJECT_ROOT}/haozgpt-web/package-lock.json" \
  "${TEMP_ROOT}/haozgpt-web/package-lock.json"

cd "${TEMP_ROOT}/haozgpt-web"

npm ci --registry=https://registry.npmjs.org/
npm run test
npm run typecheck
npm run build
