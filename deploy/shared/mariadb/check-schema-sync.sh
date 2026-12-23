#!/usr/bin/env bash
# B07 (#31) 校验：
#   1) deploy/shared/mariadb/01-schema.sql 与 LXC 副本字节一致；
#   2) 01-schema.sql 主体（USE gameeval; 之后）与 Flyway V1 基线一致；
#   3) V1 不包含 CREATE DATABASE / USE（由 Flyway 在目标 schema 内执行）。
# 用法（在仓库根目录或任意目录）：
#   ./deploy/shared/mariadb/check-schema-sync.sh
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "$SCRIPT_DIR/../../.." && pwd)"
SHARED="$SCRIPT_DIR/01-schema.sql"
LXC="$REPO_DIR/deploy/lxc-multi-ct/ct-mariadb/01-schema.sql"
V1="$REPO_DIR/src/main/resources/db/migration/V1__baseline_schema.sql"

fail=0
tmp="$(mktemp)"
trap 'rm -f "$tmp"' EXIT

if cmp -s "$SHARED" "$LXC"; then
  echo "OK  shared 01-schema.sql == LXC 01-schema.sql"
else
  echo "FAIL shared 01-schema.sql 与 LXC 副本不一致：" >&2
  diff -u "$SHARED" "$LXC" >&2 || true
  fail=1
fi

# 提取 01-schema 中 USE gameeval; 之后的主体（跳过紧随其后的空行）
awk 'BEGIN{f=0;s=0} /^USE gameeval;$/{f=1;next} f && !s && NF==0 {next} f{s=1; print}' "$SHARED" > "$tmp"
if diff -u "$tmp" "$V1" >/dev/null 2>&1; then
  echo "OK  01-schema.sql 主体 == V1__baseline_schema.sql"
else
  echo "FAIL 01-schema.sql 主体与 V1__baseline_schema.sql 不一致：" >&2
  diff -u "$tmp" "$V1" >&2 || true
  fail=1
fi

if grep -nE '^[[:space:]]*(CREATE[[:space:]]+DATABASE|USE[[:space:]])' "$V1" >/dev/null; then
  echo "FAIL V1 不得包含 CREATE DATABASE / USE：" >&2
  grep -nE '^[[:space:]]*(CREATE[[:space:]]+DATABASE|USE[[:space:]])' "$V1" >&2 || true
  fail=1
else
  echo "OK  V1 不含 CREATE DATABASE / USE"
fi

if [ "$fail" -ne 0 ]; then
  echo "Schema sync check FAILED" >&2
  exit 1
fi
echo "Schema sync check PASSED"
