#!/usr/bin/env bash
# 使用新构建的 backend 镜像和独立数据库只读账号。只给 copy 进程提供写入凭据。
set -euo pipefail
[[ $# == 1 && $1 =~ ^(inventory|copy|verify|all)$ && ${STORE_DIR:-} == /* ]] || {
  echo 'Usage: STORE_DIR=/absolute/path migrate.sh inventory|copy|verify|all' >&2
  exit 2
}
if [[ $1 == all ]]; then
  # 全量验收不接受任何分批过滤条件，包括 .env 中的默认值。
  export MIGRATION_AFTER_ID=0 MIGRATION_THROUGH_ID=9223372036854775807
  "$0" inventory
  "$0" copy
  exec "$0" verify
fi
cd "$(dirname "$0")"
source_file=()
if [[ $1 != verify ]]; then
  source_file=(-f compose.migration-source.yml)
fi
args=()
if [[ $1 == copy ]]; then
  # 仅解析 generate-env.sh 生成的两项十六进制值，不执行凭据文件。
  MIGRATION_S3_ACCESS_KEY=$(sed -n 's/^SUBMISSION_S3_ACCESS_KEY=//p' "$STORE_DIR/writer.env")
  MIGRATION_S3_SECRET_KEY=$(sed -n 's/^SUBMISSION_S3_SECRET_KEY=//p' "$STORE_DIR/writer.env")
  [[ $MIGRATION_S3_ACCESS_KEY =~ ^[a-f0-9]{20}$ && $MIGRATION_S3_SECRET_KEY =~ ^[a-f0-9]{48}$ ]] || {
    echo 'Expected a generated writer.env' >&2
    exit 2
  }
  export MIGRATION_S3_ACCESS_KEY MIGRATION_S3_SECRET_KEY
  args=(-e MIGRATION_S3_ACCESS_KEY -e MIGRATION_S3_SECRET_KEY)
fi
exec docker compose --env-file .env -f docker-compose.yml -f compose.rustfs.yml \
  -f compose.migration.yml "${source_file[@]}" run --rm --no-deps -T "${args[@]}" migration "$1"
