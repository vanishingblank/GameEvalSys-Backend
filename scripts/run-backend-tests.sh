#!/usr/bin/env bash
# 在隔离环境中运行后端构建/测试（容器化 Maven + 隔离 MariaDB/Redis）。
#
# 用法：
#   ./scripts/run-backend-tests.sh test
#   ./scripts/run-backend-tests.sh clean verify
#   ./scripts/run-backend-tests.sh test -Dtest=ScoringStandardIntegrationTest
#
# 说明：
# - 首次运行会启动 deploy/test/docker-compose.yml 中的隔离 MariaDB 11.4 + Redis 7，
#   并用权威 schema（deploy/shared/mariadb/01-schema.sql）初始化 gameeval_test。
# - 不依赖本机 JDK/Maven；需要可用的 Docker。
# - 测试库/Redis 端口默认 13306 / 16380，可通过环境变量覆盖：
#   MARIADB_TEST_PORT / REDIS_TEST_PORT / TEST_DB_NAME / MARIADB_ROOT_PASSWORD / REDIS_TEST_PASSWORD
# - 修改 schema 后如需重新初始化测试库：先 `docker compose -f deploy/test/docker-compose.yml down`。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
COMPOSE_FILE="$ROOT/deploy/test/docker-compose.yml"
MAVEN_IMAGE="${MAVEN_IMAGE:-maven:3.9-eclipse-temurin-17}"
TEST_DB_NAME="${TEST_DB_NAME:-gameeval_test}"
if [[ ! "$TEST_DB_NAME" =~ ^[a-zA-Z0-9_]{1,64}$ || "${TEST_DB_NAME,,}" =~ ^(gameeval|mysql|information_schema|performance_schema|sys)$ ]]; then
  echo "TEST_DB_NAME 必须是独立测试库名，仅支持 1–64 个字母、数字或下划线。" >&2
  exit 1
fi
MARIADB_TEST_PORT="${MARIADB_TEST_PORT:-13306}"
REDIS_TEST_PORT="${REDIS_TEST_PORT:-16380}"
MARIADB_ROOT_PASSWORD="${MARIADB_ROOT_PASSWORD:-root123456}"
REDIS_TEST_PASSWORD="${REDIS_TEST_PASSWORD:-redis123456}"

export TEST_DB_NAME MARIADB_TEST_PORT REDIS_TEST_PORT MARIADB_ROOT_PASSWORD REDIS_TEST_PASSWORD

if ! docker compose -f "$COMPOSE_FILE" up -d --wait; then
  echo "无法启动隔离测试依赖（MariaDB/Redis），请确认 Docker 可用且端口未被占用。" >&2
  exit 1
fi

# 确保测试库已按最新 schema 初始化（容器首次创建时由 init-test-db.sh 完成；
# 若测试库被手动删除，这里兜底重建）。
docker compose -f "$COMPOSE_FILE" exec -T mariadb sh -c \
  "mariadb -uroot -p\"$MARIADB_ROOT_PASSWORD\" -e \"CREATE DATABASE IF NOT EXISTS \\\`$TEST_DB_NAME\\\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;\"" >/dev/null

docker run --rm --network host \
  -v "$ROOT":/app \
  -v gameeval-m2:/root/.m2 \
  -w /app \
  -e TEST_DB_NAME \
  -e SPRING_DATASOURCE_URL="jdbc:mariadb://127.0.0.1:${MARIADB_TEST_PORT}/${TEST_DB_NAME}?useUnicode=true&characterEncoding=utf8&allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Shanghai" \
  -e SPRING_DATASOURCE_USERNAME=root \
  -e SPRING_DATASOURCE_PASSWORD="$MARIADB_ROOT_PASSWORD" \
  -e SPRING_DATA_REDIS_HOST=127.0.0.1 \
  -e SPRING_DATA_REDIS_PORT="$REDIS_TEST_PORT" \
  -e SPRING_DATA_REDIS_PASSWORD="$REDIS_TEST_PASSWORD" \
  -e SPRING_DATA_REDIS_DATABASE=1 \
  -e APP_ADMIN_INIT_ENABLED=false \
  -e APP_CACHE_SCHEDULER_ENABLED=false \
  "$MAVEN_IMAGE" mvn -B -ntp "$@"
