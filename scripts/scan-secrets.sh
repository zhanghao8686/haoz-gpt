#!/usr/bin/env bash

set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
scan_failed=false

patterns=(
  '-----BEGIN (RSA |EC |DSA |OPENSSH )?PRIVATE KEY-----'
  '(AKIA|ASIA)[0-9A-Z]{16}'
  'github_pat_[A-Za-z0-9_]{40,}'
  'gh[pousr]_[A-Za-z0-9]{36,}'
  'sk-(proj-|svcacct-)?[A-Za-z0-9_-]{32,}'
  'xox[baprs]-[A-Za-z0-9-]{20,}'
  'AIza[0-9A-Za-z_-]{35}'
  'postgres(ql)?://[^/@[:space:]]+:[^@[:space:]]+@'
)

for pattern in "${patterns[@]}"; do
  matches="$(
    rg -l --hidden \
      -g '!.git/**' \
      -g '!.env' \
      -g '!.env.*' \
      -g '!output/**' \
      -g '!**/node_modules/**' \
      -g '!**/target/**' \
      -g '!scripts/scan-secrets.sh' \
      -- "${pattern}" "${PROJECT_ROOT}" || true
  )"
  if [[ -n "${matches}" ]]; then
    printf '敏感信息扫描失败，命中高风险凭证格式:\n%s\n' "${matches}" >&2
    scan_failed=true
  fi
done

if [[ "${scan_failed}" == "true" ]]; then
  exit 1
fi

printf '敏感信息扫描通过\n'
