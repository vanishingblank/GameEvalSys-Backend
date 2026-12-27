#!/usr/bin/env bash
# Linux + Compose >= 2.24.4。只运行新建的测试栈，端口由 Docker 分配。
set -euo pipefail
umask 077
root=$(cd "$(dirname "$0")/../.." && pwd)
bff=${UPLOAD_BFF_DIR:-"$root/../GameEvalSys-Frontend/upload-bff"}
test -d "$bff/node_modules" || { echo 'Run npm ci in upload-bff first.' >&2; exit 1; }
bff=$(realpath -- "$bff")
template=
if (( $# )); then
  [[ $# == 2 && $1 == --release && -f $2 ]] || { echo 'Usage: smoke.sh [--release TEMPLATE.zip]' >&2; exit 2; }
  template=$(realpath -- "$2")
fi
cd "$root/deploy/rustfs"
tmp=$(mktemp -d)
project="gameeval-smoke-$(openssl rand -hex 8)"
compose() {
  docker compose -p "$project" --env-file "$tmp/keys/admin.env" \
    -f ../test/docker-compose.yml -f docker-compose.yml -f "$tmp/ports.yml" "$@"
}
cleanup() {
  local status=$? remaining
  if [[ -n ${http_pid:-} ]]; then
    docker stop -t 5 "$project-http" >/dev/null 2>&1 || true
    wait "$http_pid" || true
  fi
  if [[ -f "$tmp/ports.yml" ]]; then
    compose --profile setup down -v || status=1
    remaining=$(docker volume ls --filter "label=com.docker.compose.project=$project" -q) || status=1
    if [[ -n $remaining ]]; then
      echo "Check remaining test volumes for $project" >&2
      status=1
    fi
  fi
  if [[ -n ${build_volume:-} ]]; then
    docker volume rm "$build_volume" >/dev/null || status=1
  fi
  rm -rf -- "$tmp"
  exit "$status"
}
build_volume=
trap cleanup EXIT
./generate-env.sh "$tmp/keys"
unset RUSTFS_ACCESS_KEY RUSTFS_SECRET_KEY WRITER_KEY WRITER_SECRET READER_KEY READER_SECRET
export MARIADB_ROOT_PASSWORD REDIS_TEST_PASSWORD TEST_DB_NAME=gameeval_test
MARIADB_ROOT_PASSWORD=$(openssl rand -hex 20)
REDIS_TEST_PASSWORD=$(openssl rand -hex 20)
cat > "$tmp/ports.yml" <<'YAML'
services:
  # Compose 以第一个文件所在的 deploy/test 目录解析所有相对挂载。
  provision:
    volumes: !override ["../rustfs/provision.sh:/opt/provision.sh:ro"]
  mariadb:
    ports: !override ["127.0.0.1::3306"]
  redis:
    ports: !override ["127.0.0.1::6379"]
  rustfs:
    networks: [default]
    ports: ["127.0.0.1::9000"]
YAML
compose up -d --wait --wait-timeout 150 rustfs mariadb redis
compose run --rm provision
port() {
  local address
  address=$(compose port "$1" "$2")
  [[ "$address" =~ ^127\.0\.0\.1:([0-9]+)$ ]] || return 1
  echo "${BASH_REMATCH[1]}"
}
s3="http://127.0.0.1:$(port rustfs 9000)"
db=$(port mariadb 3306)
redis=$(port redis 6379)
signer=$(openssl rand -hex 24)
(
  cd "$tmp"
  set -a
  # shellcheck source=/dev/null
  source "$tmp/keys/writer.env"
  SUBMISSION_S3_ENDPOINT="$s3"
  SUBMISSION_MANIFEST="$tmp/files.json"
  SUBMISSION_SMOKE_RECEIPT_SECRET="$signer"
  node --test "$bff/test/s3.integration.test.js"
)
# 空桶上直传一次、并发合并两次和后续重试，总共只能生成两份对象。
# shellcheck disable=SC2016
objects=$(compose run --rm --no-deps -T --entrypoint /bin/sh provision -ec '
  HOME=$(mktemp -d)
  export HOME
  rc alias set store http://rustfs:9000 "$RUSTFS_ACCESS_KEY" "$RUSTFS_SECRET_KEY" >/dev/null 2>&1
  rc bucket list store/gameeval-submissions --recursive --json
' | node -p 'JSON.parse(require("node:fs").readFileSync(0, "utf8")).items.length')
[[ "$objects" == 2 ]] || { echo "Unexpected object count: $objects" >&2; exit 1; }
# 仅检查新建的合成桶，凭证经标准输入传给 curl，不出现在命令行。
key=$(node -p 'require(process.argv[1])[0].filePath.slice("/uploads/".length)' "$tmp/files.json")
expect_denied() (
  # shellcheck source=/dev/null
  source "$tmp/keys/$1.env"
  code=$(printf 'user = "%s:%s"\n' "$SUBMISSION_S3_ACCESS_KEY" "$SUBMISSION_S3_SECRET_KEY" |
    curl -q --config - --max-time 10 --aws-sigv4 aws:amz:us-east-1:s3 -sS -o /dev/null \
      -w '%{http_code}' -X "$2" "$s3/$SUBMISSION_S3_BUCKET/$3" "${@:4}")
  [[ "$code" == 403 ]] || { echo "Unexpected $1 $2 status: $code" >&2; exit 1; }
)
expect_denied writer GET "$key"
expect_denied writer PUT outside-prefix -d data
expect_denied reader PUT objects/v1/forbidden -d data
expect_denied reader GET ""
for role in writer reader; do
  expect_denied "$role" DELETE objects/v1/nonexistent
done
[[ "$(curl -q -sS --max-time 10 -o /dev/null -w '%{http_code}' "$s3/gameeval-submissions/$key")" == 403 ]]
echo 'Storage access isolation passed.'
sed "s|^SUBMISSION_S3_ENDPOINT=.*|SUBMISSION_S3_ENDPOINT=$s3|" "$tmp/keys/reader.env" > "$tmp/test.env"
cat >> "$tmp/test.env" <<ENV
FILE_RECEIPT_SECRET=$signer
SPRING_DATASOURCE_URL=jdbc:mariadb://127.0.0.1:$db/gameeval_test?serverTimezone=Asia/Shanghai
SPRING_DATASOURCE_USERNAME=root
SPRING_DATASOURCE_PASSWORD=$MARIADB_ROOT_PASSWORD
SPRING_DATA_REDIS_HOST=127.0.0.1
SPRING_DATA_REDIS_PORT=$redis
SPRING_DATA_REDIS_PASSWORD=$REDIS_TEST_PASSWORD
SPRING_DATA_REDIS_DATABASE=1
LOGGING_LEVEL_ORG_SPRINGFRAMEWORK_BOOT_AUTOCONFIGURE_SECURITY=ERROR
JAVA_TOOL_OPTIONS=-Xmx1200m -XX:ActiveProcessorCount=4
APP_ADMIN_INIT_ENABLED=false
APP_CACHE_SCHEDULER_ENABLED=false
ENV
# 独立匿名卷避免以 root 写入宿主机的构建目录。
build_volume=$(docker volume create)
mkdir "$tmp/io"
mv "$tmp/files.json" "$tmp/io/files.json"
maven_image=${MAVEN_IMAGE:-maven:3.9-eclipse-temurin-17}
maven() {
  docker run --rm --network host --env-file "$tmp/test.env" \
    -v "$root:/app:ro" --mount "type=volume,source=$build_volume,target=/app/target,volume-nocopy" -v gameeval-m2:/root/.m2 \
    -v "$tmp/io:/it" -w /app "${extra[@]}" "$maven_image" mvn -B -ntp "${@}"
}
extra=()
goal="test"
if [[ -n $template ]]; then goal=package; fi
maven -Dtest=SubmissionObjectStorageIT,SubmissionStorageTest -Dsubmission.manifest=/it/files.json "$goal"
if [[ -n $template ]]; then
  # shellcheck source=release-check.sh
  source ./release-check.sh
fi
