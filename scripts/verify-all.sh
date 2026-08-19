#!/usr/bin/env bash

set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

checks=(
  "verify-structure.sh"
  "verify-deployment.sh"
  "scan-secrets.sh"
  "verify-frontend.sh"
  "verify-backend.sh"
  "verify-e2e.sh"
  "verify-compose.sh"
)

for check in "${checks[@]}"; do
  printf '\n==> %s\n' "${check}"
  "${PROJECT_ROOT}/scripts/${check}"
done

printf '\n==> git diff --check\n'
git -C "${PROJECT_ROOT}" diff --check

printf '\nHaozGPT 全部验证通过\n'
