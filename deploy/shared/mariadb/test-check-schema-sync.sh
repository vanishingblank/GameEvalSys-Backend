#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "$SCRIPT_DIR/../../.." && pwd)"
ROOT="$(mktemp -d)"
trap 'rm -rf -- "$ROOT"' EXIT

CHECK_DIR="$ROOT/deploy/shared/mariadb"
LXC_DIR="$ROOT/deploy/lxc-multi-ct/ct-mariadb"
MIGRATIONS="$ROOT/src/main/resources/db/migration"
SHARED="$CHECK_DIR/01-schema.sql"
LXC="$LXC_DIR/01-schema.sql"
CHECK="$CHECK_DIR/check-schema-sync.sh"
V1=V1__baseline_schema.sql
V2=V2__upgrade_from_legacy_deploy_schema.sql
V3=V3__example.sql
V10=V10__later_example.sql
OUTPUT="$ROOT/check.log"

mkdir -p "$CHECK_DIR" "$LXC_DIR" "$MIGRATIONS"
cp "$SCRIPT_DIR/check-schema-sync.sh" "$CHECK"
cp "$REPO_DIR/src/main/resources/db/migration/"{"$V1","$V2"} "$MIGRATIONS/"
{
  printf 'CREATE DATABASE IF NOT EXISTS gameeval;\nUSE gameeval;\n\n'
  cat "$MIGRATIONS/$V1"
} > "$ROOT/baseline.sql"

display_failure() {
  printf 'FAIL %s\n' "$1" >&2
  cat "$OUTPUT" >&2
  exit 1
}

expect_pass() {
  bash "$CHECK" > "$OUTPUT" 2>&1 || display_failure "$1"
  printf 'OK  %s\n' "$1"
}

expect_failure() {
  local label="$1" diagnostic="$2"
  if bash "$CHECK" > "$OUTPUT" 2>&1; then
    display_failure "$label（预期拒绝）"
  fi
  grep -Fq "$diagnostic" "$OUTPUT" || display_failure "$label（错误诊断不符）"
  printf 'OK  %s\n' "$label"
}

write_block() {
  local migration="$1"
  printf '%s\n' "-- BEGIN $migration"
  cat "$MIGRATIONS/$migration"
  printf '%s\n' "-- END $migration"
}

write_installers() {
  local migration
  {
    cat "$ROOT/baseline.sql"
    for migration in "$@"; do
      write_block "$migration"
    done
  } > "$SHARED"
  cp "$SHARED" "$LXC"
}

write_installers
expect_pass 'V1/V2 基线兼容'

printf 'ALTER TABLE project ADD COLUMN IF NOT EXISTS example INT DEFAULT 5;\n' > "$MIGRATIONS/$V3"
printf 'ALTER TABLE project ADD COLUMN IF NOT EXISTS later_example INT;\n' > "$MIGRATIONS/$V10"
write_installers "$V3" "$V10"
expect_pass 'V3/V10 按数值升序，允许空号'

printf '\n' >> "$LXC"
expect_failure 'LXC 字节级漂移' 'LXC 副本不一致'
write_installers "$V3" "$V10"

sed -i 's/DEFAULT 5/DEFAULT 6/' "$SHARED"
cp "$SHARED" "$LXC"
expect_failure '安装增量中列默认值被修改' '安装主体或增量'
write_installers "$V3" "$V10"

sed -i '/ADD COLUMN IF NOT EXISTS example/d' "$SHARED"
cp "$SHARED" "$LXC"
expect_failure '安装增量中新增列遗漏' '安装主体或增量'

write_installers "$V10"
expect_failure '缺少 V3 整块安装增量' '安装主体或增量'

write_installers "$V10" "$V3"
expect_failure '安装增量顺序颠倒' '安装主体或增量'

write_installers "$V3" "$V10"
sed -i '/^-- END V3__example\.sql$/d' "$SHARED"
cp "$SHARED" "$LXC"
expect_failure '缺少 V3 结束边界' '安装主体或增量'

write_installers "$V3" "$V10"
sed -i '/^-- BEGIN V10__later_example\.sql$/i\-- 安装脚本中的额外内容' "$SHARED"
cp "$SHARED" "$LXC"
expect_failure '增量间额外内容' '安装主体或增量'

write_installers "$V3" "$V10"
printf '%s\n' '-- unexpected tail' >> "$MIGRATIONS/$V3"
expect_failure 'Flyway V3 发生漂移' '安装主体或增量'
sed -i '$d' "$MIGRATIONS/$V3"

mkdir -p "$MIGRATIONS/nested"
cp "$MIGRATIONS/$V3" "$MIGRATIONS/nested/V3__duplicate.sql"
expect_failure '重复的数值迁移版本' '迁移版本重复'
rm "$MIGRATIONS/nested/V3__duplicate.sql"

cp "$MIGRATIONS/$V3" "$MIGRATIONS/V5_wrong_separator.sql"
expect_failure '迁移名称缺少双下划线' '无效迁移文件名'
rm "$MIGRATIONS/V5_wrong_separator.sql"

cp "$MIGRATIONS/$V3" "$MIGRATIONS/V03__leading_zero.sql"
expect_failure '迁移版本含前导零' '无效迁移文件名'
rm "$MIGRATIONS/V03__leading_zero.sql"

printf '%s\n' '-- BEGIN V4__fake.sql' >> "$MIGRATIONS/$V3"
write_installers "$V3" "$V10"
expect_failure '迁移内含保留的边界标记' '迁移内含保留边界'
sed -i '$d' "$MIGRATIONS/$V3"

printf '%s' '-- 缺少末尾换行' >> "$MIGRATIONS/$V3"
write_installers "$V3" "$V10"
expect_failure '迁移缺少末尾换行' '迁移须以换行结尾'
sed -i '$d' "$MIGRATIONS/$V3"

write_installers "$V3" "$V10"
sed -i 's/SET NAMES utf8mb4;/SET NAMES utf8;/' "$SHARED"
cp "$SHARED" "$LXC"
expect_failure '两份安装脚本的 V1 主体同时被修改' '安装主体或增量'

sed -i 's/SET NAMES utf8mb4;/SET NAMES utf8;/' "$MIGRATIONS/$V1"
expect_failure 'Flyway V1 和两份安装脚本的 V1 主体同时被修改' 'V1 校验摘要不一致'
cp "$REPO_DIR/src/main/resources/db/migration/$V1" "$MIGRATIONS/$V1"

write_installers "$V3" "$V10"
printf '\n' >> "$MIGRATIONS/$V2"
expect_failure 'Flyway V2 被修改' 'V2 校验摘要不一致'
rm "$MIGRATIONS/$V2"
expect_failure 'Flyway V2 缺失' '缺少 V2'
