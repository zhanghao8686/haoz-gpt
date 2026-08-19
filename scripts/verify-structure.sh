#!/usr/bin/env bash

set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

required_paths=(
  "haozgpt-web/package.json"
  "haozgpt-server/pom.xml"
  "haozgpt-server/mvnw"
  "haozgpt-server/haozgpt-bom/pom.xml"
  "haozgpt-server/haozgpt-components/pom.xml"
  "haozgpt-server/haozgpt-components/haozgpt-component-web/pom.xml"
  "haozgpt-server/haozgpt-components/haozgpt-component-security/pom.xml"
  "haozgpt-server/haozgpt-components/haozgpt-component-mybatis/pom.xml"
  "haozgpt-server/haozgpt-components/haozgpt-component-mybatis/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports"
  "haozgpt-server/haozgpt-components/haozgpt-component-ai/pom.xml"
  "haozgpt-server/haozgpt-components/haozgpt-component-vector/pom.xml"
  "haozgpt-server/haozgpt-components/haozgpt-component-storage/pom.xml"
  "haozgpt-server/haozgpt-components/haozgpt-component-biz-operate-log/pom.xml"
  "haozgpt-server/haozgpt-components/haozgpt-component-biz-operate-log/src/main/java/com/haozgpt/operatelog/core/OperateLogRecorder.java"
  "haozgpt-server/haozgpt-modules/pom.xml"
  "haozgpt-server/haozgpt-modules/haozgpt-module-system/pom.xml"
  "haozgpt-server/haozgpt-modules/haozgpt-module-knowledge/pom.xml"
  "haozgpt-server/haozgpt-modules/haozgpt-module-agent/pom.xml"
  "haozgpt-server/haozgpt-boot/pom.xml"
  "haozgpt-server/haozgpt-boot/src/main/java/com/haozgpt/boot/HaozGptApplication.java"
  "haozgpt-server/haozgpt-boot/src/test/java/com/haozgpt/boot/PlatformCompatibilityTest.java"
  "haozgpt-server/config/checkstyle/checkstyle.xml"
  "db/migration/V1__create_system_foundation.sql"
  ".github/workflows/verify.yml"
)

missing_paths=()
for relative_path in "${required_paths[@]}"; do
  if [[ ! -e "${PROJECT_ROOT}/${relative_path}" ]]; then
    missing_paths+=("${relative_path}")
  fi
done

if ((${#missing_paths[@]} > 0)); then
  printf '缺少必需工程路径:\n' >&2
  printf '  - %s\n' "${missing_paths[@]}" >&2
  exit 1
fi

if ! rg -q 'maven-checkstyle-plugin' "${PROJECT_ROOT}/haozgpt-server/pom.xml"; then
  printf '后端 Maven verify 尚未接入 Checkstyle\n' >&2
  exit 1
fi

if find "${PROJECT_ROOT}" -mindepth 1 -maxdepth 3 \
    \( -name 'sa-admin' -o -name 'sa-base' -o -name 'smart-admin-*' \) \
    -print -quit | grep -q .; then
  printf '检测到未允许整体迁移的 SmartAdmin 目录\n' >&2
  exit 1
fi

if rg -q 'packages\.aliyun\.com|synergy-frontend-npm' \
    "${PROJECT_ROOT}/haozgpt-web/package-lock.json"; then
  printf '检测到公开 npm 锁文件包含私有 Registry 地址\n' >&2
  exit 1
fi

printf '工程结构检查通过\n'
