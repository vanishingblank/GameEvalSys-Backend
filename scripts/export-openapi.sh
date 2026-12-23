#!/usr/bin/env bash
# F07-B（#33）：重新生成 / 校验 OpenAPI 契约快照 docs/api/openapi.json。
#
# 原理：以测试方式启动完整 Spring 上下文（test profile + 隔离 MariaDB/Redis），
# 用 super_admin 登录后通过 MockMvc 请求 /v3/api-docs，将 springdoc 自动生成的契约
# 去除 servers 并规范化（排序 keys/数组）后写入快照；校验模式则与快照比较，不一致即失败。
# CI 的 `clean verify` 会自动执行 OpenApiContractTest 完成同样的校验，无需运行本脚本。
#
# 用法：
#   ./scripts/export-openapi.sh              # 更新快照（等价于 --update）
#   ./scripts/export-openapi.sh --update     # 同上
#   ./scripts/export-openapi.sh --check      # 仅校验（运行 OpenApiContractTest + OpenApiDisabledTest）
#
# 运行器（默认容器化 Maven + deploy/test 隔离依赖）：
#   TEST_RUNNER=/path/to/runner.sh           # 覆写测试运行器（例如隔离 worktree 的 .work/run-be-tests.sh）
#   直接使用宿主机 Maven + 已启动的隔离依赖时，可用：
#     SPRING_DATASOURCE_URL=... SPRING_DATA_REDIS_*... ./mvnw -B -ntp test \
#       -Dtest=OpenApiContractTest -Dopenapi.update=true
# 快照路径覆写：
#   OPENAPI_SNAPSHOT=/path/to/openapi.json ./scripts/export-openapi.sh
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SNAPSHOT="${OPENAPI_SNAPSHOT:-$ROOT/docs/api/openapi.json}"
RUNNER="${TEST_RUNNER:-$ROOT/scripts/run-backend-tests.sh}"

usage() {
  sed -n '2,24p' "$0" | sed 's/^# \{0,1\}//'
}

MODE="${1:---update}"
case "$MODE" in
  --update|-u|update)
    TEST_ARGS=("-Dtest=OpenApiContractTest" "-Dopenapi.update=true")
    ACTION="更新"
    ;;
  --check|-c|check)
    TEST_ARGS=("-Dtest=OpenApiContractTest,OpenApiDisabledTest")
    ACTION="校验"
    ;;
  -h|--help|help)
    usage
    exit 0
    ;;
  *)
    echo "未知参数: $MODE（支持 --update / --check / --help）" >&2
    usage >&2
    exit 2
    ;;
esac

if [[ ! -f "$RUNNER" ]]; then
  echo "测试运行器不存在: $RUNNER" >&2
  echo "可通过 TEST_RUNNER 指定（默认: scripts/run-backend-tests.sh），或按 docs/api/README.md 直接运行 Maven。" >&2
  exit 1
fi

if [[ -n "${OPENAPI_SNAPSHOT:-}" ]]; then
  TEST_ARGS+=("-Dopenapi.snapshot=$OPENAPI_SNAPSHOT")
fi

echo "[openapi] ${ACTION}契约：$SNAPSHOT"
echo "[openapi] 运行器：$RUNNER"
echo "[openapi] 命令：$RUNNER test ${TEST_ARGS[*]}"
bash "$RUNNER" test "${TEST_ARGS[@]}"

if [[ "$MODE" != "--check" && "$MODE" != "-c" && "$MODE" != "check" ]]; then
  if [[ ! -s "$SNAPSHOT" ]]; then
    echo "[openapi] 未生成快照文件: $SNAPSHOT" >&2
    exit 1
  fi
  echo "[openapi] 快照已更新：$SNAPSHOT"
  echo "[openapi] 请检查 git diff 并在评审中确认契约变更（路径/方法/schema/字段）。"
else
  echo "[openapi] 契约与快照一致。"
fi
