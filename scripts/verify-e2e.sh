#!/usr/bin/env bash

set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TEMP_ROOT="$(mktemp -d "${TMPDIR:-/tmp}/haozgpt-e2e-verify.XXXXXX")"
trap 'rm -rf "${TEMP_ROOT}"' EXIT

tar \
  --exclude='./node_modules' \
  --exclude='./dist' \
  --exclude='./output' \
  -C "${PROJECT_ROOT}/haozgpt-web" \
  -cf - . | tar -C "${TEMP_ROOT}" -xf -

node "${PROJECT_ROOT}/scripts/normalize-npm-lock-registry.mjs" \
  "${PROJECT_ROOT}/haozgpt-web/package-lock.json" \
  "${TEMP_ROOT}/package-lock.json"

cd "${TEMP_ROOT}"
npm ci --registry=https://registry.npmjs.org/
if [[ "${CI:-}" == "true" ]]; then
  npx playwright install --with-deps chromium
elif [[ -x "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome" ]] \
    || command -v google-chrome >/dev/null 2>&1; then
  export PLAYWRIGHT_CHANNEL=chrome
else
  npx playwright install chromium
fi

export HAOZGPT_E2E_OUTPUT_DIR="${HAOZGPT_E2E_OUTPUT_DIR:-${PROJECT_ROOT}/haozgpt-web/output/playwright/e2e-results}"
npm run test:e2e -- "$@"
