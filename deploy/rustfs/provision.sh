#!/bin/sh
# 仅初始化新桶。若已存在则停止，避免覆盖既有用户或策略。
set -eu
: "${WRITER_KEY:?}" "${WRITER_SECRET:?}" "${READER_KEY:?}" "${READER_SECRET:?}"
HOME=$(mktemp -d)
export HOME
umask 077
bucket=gameeval-submissions
run_rc() {
  rc "$@" >/dev/null 2>&1 || { echo "RustFS initialization failed at $1 $2" >&2; exit 1; }
}
run_rc alias set store http://rustfs:9000 "$RUSTFS_ACCESS_KEY" "$RUSTFS_SECRET_KEY"
rc bucket list store --json > "$HOME/buckets" 2>/dev/null || { echo 'Bucket check failed' >&2; exit 1; }
if grep -q '"key"[[:space:]]*:[[:space:]]*"gameeval-submissions"' "$HOME/buckets"; then
  echo 'Bucket already exists. Only provision a fresh instance.' >&2
  exit 1
fi
run_rc bucket create "store/$bucket"
grant() {
  policy="gameeval-$1"
  printf '{"Version":"2012-10-17","Statement":[{"Effect":"Allow","Action":["s3:%s"],"Resource":["arn:aws:s3:::%s/objects/v1/*"]}]}\n' \
    "$2" "$bucket" > "$HOME/policy.json"
  run_rc admin policy create store "$policy" "$HOME/policy.json"
  run_rc admin user add store "$3" "$4"
  run_rc admin policy attach store "$policy" --user "$3"
}
grant writer PutObject "$WRITER_KEY" "$WRITER_SECRET"
grant reader GetObject "$READER_KEY" "$READER_SECRET"
echo 'Private submission bucket and service accounts initialized.'
