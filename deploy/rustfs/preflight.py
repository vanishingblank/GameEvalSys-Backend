#!/usr/bin/env python3
"""单机完整迁移前只读检查 Compose 渲染结果。不要把解析出的环境或异常原文写入日志。"""
import json
import os
import re
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent


def compose(directory, *options):
    result = subprocess.run(
        ["docker", "compose", *options, "config", "--format", "json"],
        cwd=directory, capture_output=True, timeout=30, check=False,
    )
    if result.returncode:
        raise ValueError
    return json.loads(result.stdout)


def deployment(directory, role):
    return compose(directory, "--env-file", ".env", "--env-file", role,
                   "-f", "docker-compose.yml", "-f", "compose.rustfs.yml",
                   "-f", "compose.objects-only.yml")


def main():
    store = Path(os.environ.get("STORE_DIR", ""))
    if not store.is_absolute():
        print("请设置绝对路径 STORE_DIR。", file=sys.stderr)
        return 2
    backend = HERE.parent / "docker-single"
    frontend = HERE.parents[2] / "GameEvalSys-Frontend/deploy/manual"
    for directory, name in ((backend, ".env"), (frontend, ".env"), (store, "admin.env"),
                            (store, "reader.env"), (store, "writer.env"), (store, "migration-db.env")):
        if not (directory / name).is_file():
            label = "STORE_DIR" if directory == store else directory.name
            print(f"缺少 {label}/{name}", file=sys.stderr)
            return 2

    base = compose(HERE, "--env-file", store / "admin.env", "-f", "docker-compose.yml", "--profile", "setup")
    be = deployment(backend, store / "reader.env")
    fe = deployment(frontend, store / "writer.env")
    job = compose(backend, "--env-file", ".env", "-f", "docker-compose.yml", "-f", "compose.rustfs.yml",
                  "-f", "compose.migration.yml", "-f", "compose.migration-source.yml", "--profile", "migration")
    admin = base["services"]["provision"]["environment"]
    java = be["services"]["backend"]["environment"]
    bff = fe["services"]["gameevaluate-upload-bff"]["environment"]
    cli = job["services"]["migration"]["environment"]
    errors = []

    def check(ok, message):
        if not ok:
            errors.append(message)

    for key in ("JWT_SECRET", "FILE_RECEIPT_SECRET"):
        value = java.get(key) or ""
        # JWT 按 UTF-8 密钥字节数检查，回执按 Java 和 JavaScript 的 UTF-16 长度检查。
        jwt = key == "JWT_SECRET"
        size = len(value.encode("utf-8")) if jwt else len(value.encode("utf-16-le")) // 2
        unit = "字节" if jwt else "字符"
        marker = value.strip().lower().lstrip("<").replace("_", "-")
        check(size >= 32 and marker and not marker.startswith(("change-me", "replace-with"))
              and value == bff.get(key), f"{key} 需要两端一致、至少 32 {unit}且已替换模板值")
    check(java.get("JWT_SECRET") != java.get("FILE_RECEIPT_SECRET"), "JWT 和回执必须使用不同密钥")
    check(bff.get("AUTH_MODE", "required") == "required", "BFF 未开启鉴权")
    for key, default in (("FILE_RECEIPT_ISSUER", "upload-bff"), ("FILE_RECEIPT_AUDIENCE", "game-evaluate-backend")):
        check(java.get(key) == (bff.get(key) or default), f"{key} 两端不一致")

    for key, expected in (("SUBMISSION_STORAGE", "s3"), ("SUBMISSION_S3_ENDPOINT", "http://rustfs:9000"),
                          ("SUBMISSION_S3_BUCKET", "gameeval-submissions"), ("SUBMISSION_S3_REGION", "us-east-1")):
        check(all(env.get(key) == expected for env in (java, bff, cli)), f"{key} 与内置 RustFS 部署不一致")
    for env, role in ((java, "READER"), (cli, "READER"), (bff, "WRITER")):
        for field, suffix in (("ACCESS_KEY", "KEY"), ("SECRET_KEY", "SECRET")):
            value = env.get("SUBMISSION_S3_" + field)
            check(value and value == admin.get(role + "_" + suffix), f"{role} 凭据与初始化配置不一致")
    check(len({admin.get(key) for key in ("WRITER_KEY", "READER_KEY", "RUSTFS_ACCESS_KEY")}) == 3,
          "存储管理、读取和写入账号必须分开")
    check(java.get("SUBMISSION_LEGACY_STORAGE") == "s3", "未启用历史对象读取")
    check(all(conf["networks"]["storage"]["name"] == base["networks"]["storage"]["name"]
              for conf in (be, fe, job)), "RustFS 网络名不匹配，请检查 COMPOSE_PROJECT_NAME")
    check(base["networks"]["storage"].get("internal") and not base["services"]["rustfs"].get("ports"),
          "内置 RustFS 应只使用私有网络且不发布端口")

    db = java["DB_NAME"]
    port = str(java["DB_PORT"])
    url = cli.get("MIGRATION_DB_URL", "")
    host = re.escape(java["DB_HOST"])
    address = host + (r"(?::3306)?" if port == "3306" else ":" + re.escape(port))
    check(re.fullmatch("jdbc:mariadb://" + address + "/" + re.escape(db) + r"(?:\?sslMode=verify-full)?", url),
          "迁移 DB 地址或库名与 Java 不一致，请核对 MIGRATION_DB_URL")
    user = (cli.get("MIGRATION_DB_USER") or "").strip()
    password = (cli.get("MIGRATION_DB_PASSWORD") or "").strip()
    check(user and user.lower() not in ("root", java["DB_USER"].lower()) and password
          and not any(value.startswith("<") and value.endswith(">") for value in (user, password)),
          "请配置独立的数据库只读账号和密码")
    for error in dict.fromkeys(errors):
        print("未通过 · " + error, file=sys.stderr)
    if errors:
        return 1
    print("配置预检通过。未连接数据库或桶，仍须验收权限、备份和全部附件。")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, subprocess.SubprocessError, KeyError, TypeError, ValueError):
        print("无法解析单机配置，请检查 Docker Compose 版本、配置文件与目录权限。", file=sys.stderr)
        sys.exit(2)
