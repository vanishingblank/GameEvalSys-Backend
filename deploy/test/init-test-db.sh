#!/bin/sh
# 初始化隔离测试库：把权威 schema 中的 gameeval 库名改写为测试库名后导入。
# 可在 mariadb 容器的 docker-entrypoint-initdb.d 中执行（走本地 socket），
# 也可在 CI 中通过 MARIADB_HOST=127.0.0.1 走 TCP 执行。
set -eu

DB="${TEST_DB_NAME:-gameeval_test}"
SCHEMA="${SCHEMA_FILE:-/schema/01-schema.sql}"
ROOT_PW="${MARIADB_ROOT_PASSWORD:-root123456}"
HOST="${MARIADB_HOST:-}"

if [ -n "$HOST" ]; then
  CONN="-h $HOST -P ${MARIADB_PORT:-3306}"
else
  CONN=""
fi

mariadb $CONN -uroot -p"$ROOT_PW" -e "CREATE DATABASE IF NOT EXISTS \`$DB\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
sed -e "s/CREATE DATABASE IF NOT EXISTS gameeval/CREATE DATABASE IF NOT EXISTS $DB/" \
    -e "s/^USE gameeval;/USE $DB;/" "$SCHEMA" | mariadb $CONN -uroot -p"$ROOT_PW" "$DB"
echo "Initialized test database '$DB' from $SCHEMA"
