#!/bin/sh
# 创建只读端、只写端和管理端各自的配置。目标目录必须为新目录。
set -eu
umask 077
dir=${1:?Usage: generate-env.sh /absolute/path/to/new-secret-directory}
case "$dir" in /*) ;; *) exit 2 ;; esac
command -v openssl >/dev/null
mkdir "$dir"
credential() {
  key=$(openssl rand -hex 10)
  secret=$(openssl rand -hex 24)
  printf '%s=%s\n%s=%s\n' "$1" "$key" "$2" "$secret" >> "$dir/admin.env"
}
credential RUSTFS_ACCESS_KEY RUSTFS_SECRET_KEY
for role in writer reader; do
  case "$role" in
    writer) credential WRITER_KEY WRITER_SECRET ;;
    reader) credential READER_KEY READER_SECRET ;;
  esac
  cat > "$dir/$role.env" <<ENV
SUBMISSION_STORAGE=s3
SUBMISSION_S3_ENDPOINT=http://rustfs:9000
SUBMISSION_S3_REGION=us-east-1
SUBMISSION_S3_BUCKET=gameeval-submissions
SUBMISSION_S3_ACCESS_KEY=$key
SUBMISSION_S3_SECRET_KEY=$secret
ENV
done
