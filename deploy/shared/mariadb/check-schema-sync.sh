#!/usr/bin/env bash
# 校验固定的 Flyway V1/V2、两份安装脚本和按版本追加的 V3+ 片段。
# 用法：./deploy/shared/mariadb/check-schema-sync.sh
set -euo pipefail
export LC_ALL=C

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "$SCRIPT_DIR/../../.." && pwd)"
SHARED="$SCRIPT_DIR/01-schema.sql"
LXC="$REPO_DIR/deploy/lxc-multi-ct/ct-mariadb/01-schema.sql"
MIGRATIONS="$REPO_DIR/src/main/resources/db/migration"
V1="$MIGRATIONS/V1__baseline_schema.sql"
V2="$MIGRATIONS/V2__upgrade_from_legacy_deploy_schema.sql"

fail() {
  printf 'FAIL %s\n' "$1" >&2
  exit 1
}

check_frozen_migration() {
  local version="$1" migration="$2" expected="$3" checksum
  [[ -f "$migration" ]] || fail "缺少 $version 迁移文件：${migration##*/}"
  checksum="$(sha256sum < "$migration")"
  [[ "${checksum%% *}" == "$expected" ]] || fail "$version 校验摘要不一致：${migration##*/}"
}

cmp -s "$SHARED" "$LXC" || fail 'shared 01-schema.sql 与 LXC 副本不一致'
echo 'OK  shared 01-schema.sql == LXC 01-schema.sql'

# 固定已发布文件的原始字节，防止迁移和安装副本一起改动。
check_frozen_migration V1 "$V1" 4c11ebd3d83291b63fbf8d30b054540f0831581ac6aa7a9b20eafa86c3681d1d
check_frozen_migration V2 "$V2" a05b3978a347c189a20ff9398f66205bb36625311e27640153f0ad18807a331b
if grep -qiE '^[[:space:]]*(CREATE[[:space:]]+DATABASE|USE[[:space:]])' "$V1"; then
  fail 'V1 不得包含 CREATE DATABASE / USE'
fi
echo 'OK  Flyway V1/V2 校验摘要一致，V1 不含 CREATE DATABASE / USE'

work="$(mktemp -d)"
trap 'rm -rf -- "$work"' EXIT
# Flyway 递归查找 SQL 文件。先查名再排序，避免遗漏无效或重复版本。
find -L "$MIGRATIONS" -type f -iname '*.sql' -print0 > "$work/files"
: > "$work/versions"
while IFS= read -r -d '' migration; do
  if [[ "$migration" == "$V1" || "$migration" == "$V2" ]]; then
    continue
  fi
  name="${migration##*/}"
  if [[ ! "$name" =~ ^V([1-9][0-9]*)__[A-Za-z0-9][A-Za-z0-9_-]*\.sql$ ]]; then
    fail "无效迁移文件名：$name"
  fi
  version="${BASH_REMATCH[1]}"
  if [[ "$version" == 1 || "$version" == 2 ]]; then
    fail "迁移版本重复：V$version ($name)"
  fi
  printf '%s %s\0' "$version" "$migration" >> "$work/versions"
done < "$work/files"
sort -z -n -o "$work/versions" "$work/versions"

previous_version=''
cat "$V1" > "$work/expected"
printf '\n' > "$work/newline"
while IFS= read -r -d '' entry; do
  version="${entry%% *}"
  migration="${entry#* }"
  name="${migration##*/}"
  [[ "$version" != "$previous_version" ]] || fail "迁移版本重复：V$version ($name)"
  if grep -qE '^[[:blank:]]*--[[:blank:]]+(BEGIN|END)[[:blank:]]+V[0-9]' "$migration"; then
    fail "迁移内含保留边界：$name"
  fi
  tail -c 1 "$migration" | cmp -s - "$work/newline" || fail "迁移须以换行结尾：$name"
  {
    printf '%s\n' "-- BEGIN $name"
    cat "$migration"
    printf '%s\n' "-- END $name"
  } >> "$work/expected"
  previous_version="$version"
done < "$work/versions"

# 定位 USE 后的首个非空行，随后用原始字节比较主体，保留行尾和增量边界。
body_line="$(awk '
  !seen_use && /^USE gameeval;$/ { seen_use = 1; next }
  seen_use && NF { print NR; exit }
' "$SHARED")"
[[ -n "$body_line" ]] || fail '安装脚本缺少 USE gameeval; 或其后的主体'
tail -n "+$body_line" "$SHARED" > "$work/actual"
if ! cmp -s "$work/expected" "$work/actual"; then
  cmp "$work/expected" "$work/actual" >&2 || true
  fail '安装主体或增量与 Flyway V1/V3+ 不一致（核对原文、版本顺序和边界）'
fi

echo 'OK  01-schema.sql 主体及安装增量与 Flyway V1/V3+ 字节一致'
echo 'Schema sync check PASSED'
