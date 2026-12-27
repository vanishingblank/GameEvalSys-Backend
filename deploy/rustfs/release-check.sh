# shellcheck shell=bash
# 仅由 smoke.sh --release 引入。复用一次性项目、随机端口与凭据。
: "${project:?}" "${tmp:?}" "${template:?}"
access=$(openssl rand -hex 24)
printf 'JWT_SECRET=%s\n' "$access" >> "$tmp/test.env"
touch "$tmp/io/disposable"
extra=(--name "$project-http")
maven -Dtest=TemplateLiveIT test > "$tmp/http.log" 2>&1 &
http_pid=$!
timeout_at=$((SECONDS + 180))
until [[ -s "$tmp/io/port" ]]; do
  if ! kill -0 "$http_pid" 2>/dev/null || (( SECONDS > timeout_at )); then
    echo 'TemplateLiveIT startup failed or timed out' >&2
    grep -E 'Tests run:|^\[ERROR\] .*\.java:' "$tmp/http.log" | tail -5 >&2 || true
    exit 1
  fi
  sleep 1
done
(
  cd "$tmp"
  set -a
  # shellcheck source=/dev/null
  source "$tmp/keys/writer.env"
  TEMPLATE_API_PORT=$(<"$tmp/io/port")
  TEMPLATE_PASSWORD=$(<"$tmp/io/password")
  TEMPLATE_ZIP="$template"
  TEMPLATE_PDF="$tmp/io/defense.pdf"
  SUBMISSION_S3_ENDPOINT="$s3"
  JWT_SECRET="$access"
  FILE_RECEIPT_SECRET="$signer"
  node "$bff/scripts/template-flow.mjs"
)
touch "$tmp/io/done"
if ! wait "$http_pid"; then
  grep -E 'Tests run:|TemplateLiveIT.java:|^\[ERROR\] .*\.java:' "$tmp/http.log" | tail -5 >&2 || true
  exit 1
fi
http_pid=
grep '^Template extraction PASS' "$tmp/http.log"

# 用夹具中的两个历史提交模拟共享内容，真实库的只读迁移账号没有 UPDATE 权限。
sql() {
  compose exec -T mariadb sh -ec 'export MYSQL_PWD="$MARIADB_ROOT_PASSWORD"; exec mariadb -uroot -BN gameeval_test'
}
mkdir -p "$tmp/legacy/test" "$tmp/restored" "$tmp/job"
cp "$template" "$tmp/legacy/test/project.zip"
cp "$tmp/io/defense.pdf" "$tmp/legacy/test/defense.pdf"
tar -cf "$tmp/legacy.tar" -C "$tmp/legacy" .
tar -xf "$tmp/legacy.tar" -C "$tmp/restored"
archive="$tmp/legacy/test/project.zip"
defense="$tmp/legacy/test/defense.pdf"
password=$(openssl rand -hex 20)
sql <<SQL
UPDATE submission_record SET
 file_path='/uploads/test/project.zip', file_hash='$(sha256sum "$archive" | cut -d' ' -f1)', file_size=$(stat -c %s "$archive"),
 ppt_path='/uploads/test/defense.pdf', ppt_hash='$(sha256sum "$defense" | cut -d' ' -f1)', ppt_size=$(stat -c %s "$defense")
 WHERE id IN (9001,9002);
CREATE USER 'migration'@'%' IDENTIFIED BY '$password';
GRANT SELECT ON gameeval_test.submission_record TO 'migration'@'%';
CREATE DATABASE gameeval_restore;
SQL
# 备份恢复到另一个空库，仅处理这次新建的测试项目。
compose exec -T mariadb sh -ec 'export MYSQL_PWD="$MARIADB_ROOT_PASSWORD"; exec mariadb-dump -uroot --single-transaction --hex-blob gameeval_test' > "$tmp/test.sql"
compose exec -T mariadb sh -ec 'export MYSQL_PWD="$MARIADB_ROOT_PASSWORD"; exec mariadb -uroot gameeval_restore' < "$tmp/test.sql"
snapshot() {
  printf 'SELECT * FROM %s.submission_record ORDER BY id; SELECT * FROM %s.submission_score ORDER BY id;\n' "$1" "$1" | sql | sha256sum
}
before=$(snapshot gameeval_test)
[[ $before == "$(snapshot gameeval_restore)" ]]
sql > "$tmp/io/legacy.tsv" <<'SQL'
SELECT file_path,file_hash,file_size FROM submission_record WHERE id=9001
UNION ALL SELECT ppt_path,ppt_hash,ppt_size FROM submission_record WHERE id=9001;
SQL
[[ $(wc -l < "$tmp/io/legacy.tsv") == 2 ]]

# 运行与单机部署相同的入口和 Compose 服务，镜像只替换 Java 运行时与刚构建的 jar。
docker run --rm --network none -v "$build_volume:/build:ro" -v "$tmp/job:/out" \
  --entrypoint cp "$maven_image" /build/gameEval-0.0.1-SNAPSHOT.jar /out/app.jar
cp "$root/deploy/docker-single/"{migrate.sh,compose.migration.yml,compose.migration-source.yml} "$tmp/job/"
cat > "$tmp/keys/migration-db.env" <<ENV
MIGRATION_DB_URL=jdbc:mariadb://mariadb:3306/gameeval_test
MIGRATION_DB_USER=migration
MIGRATION_DB_PASSWORD=$password
ENV
cat > "$tmp/job/.env" <<ENV
COMPOSE_PROJECT_NAME=$project-job
MIGRATION_IMAGE=$maven_image
UPLOAD_DIR=$tmp/legacy
ENV
cat > "$tmp/job/docker-compose.yml" <<YAML
services:
  migration:
    volumes:
      - "$tmp/job/app.jar:/app/app.jar:ro"
networks:
  gameeval-net:
    external: true
    name: ${project}_default
YAML
cat > "$tmp/job/compose.rustfs.yml" <<YAML
networks:
  storage:
    external: true
    name: ${project}_storage
YAML
# 明确隔离宿主机上可能导出的部署参数。
unset COMPOSE_PROJECT_NAME MIGRATION_IMAGE UPLOAD_DIR MIGRATION_AFTER_ID MIGRATION_THROUGH_ID
job() {
  local code=0
  STORE_DIR="$tmp/keys" "$tmp/job/migrate.sh" "$1" > "$tmp/job.log" 2>&1 || code=$?
  grep -E '^(row=|mode=|migration stopped|EMPTY:|Error:|Caused by: java.lang.ClassNotFoundException)' "$tmp/job.log" || true
  if [[ $code != "$2" ]] || ! grep -Eq "$3" "$tmp/job.log"; then
    echo "Migration $1 failed expectation (exit $code)" >&2
    exit 1
  fi
}
# 相同大小、不同内容，必须在复制前失败。
printf '!' | dd of="$archive" bs=1 count=1 conv=notrunc status=none
job all 1 'mode=inventory .* failed=2$'
if grep -q 'mode=copy ' "$tmp/job.log"; then exit 1; fi
cp "$tmp/restored/test/project.zip" "$archive"
job verify 1 'native=2 .* failed=4$'
MIGRATION_THROUGH_ID=9001 job copy 0 'rows=1 lastId=9001 legacy=2 native=0 copied=2 existing=0 failed=0$'
MIGRATION_THROUGH_ID=9001 job all 0 'mode=copy rows=3 .* legacy=4 native=2 copied=0 existing=4 failed=0$'
grep -Eq '^mode=verify rows=3 .* failed=0$' "$tmp/job.log"
# 冷备份完整存储卷，在全新卷恢复对象与授权数据，再用同一只读账号验收。
compose stop rustfs
cat >> "$tmp/ports.yml" <<YAML
    volumes: !override ["recovered:/data"]
  restore:
    profiles: [setup]
    image: "$maven_image"
    network_mode: none
    # 声明两卷，确保 down -v 同时清理切换前、后的测试数据。
    volumes: ["objects:/original:ro", "recovered:/restore"]
    entrypoint: ["tar", "-xpf", "-", "-C", "/restore"]
volumes:
  recovered:
YAML
compose run --rm -T --no-deps --entrypoint tar restore -cpf - -C /original . > "$tmp/bucket.tar"
compose run --rm -T --no-deps restore < "$tmp/bucket.tar"
compose up -d --no-deps --force-recreate --wait --wait-timeout 120 rustfs
sed -i "s|^SUBMISSION_S3_ENDPOINT=.*|SUBMISSION_S3_ENDPOINT=http://127.0.0.1:$(port rustfs 9000)|" "$tmp/test.env"
# 原目录离线，验证读取只依赖恢复后的桶。随后从只读备份回退。
mv "$tmp/legacy" "$tmp/offline"
job verify 0 'mode=verify rows=3 .* legacy=4 native=2 .* failed=0$'
[[ $before == "$(snapshot gameeval_test)" ]]
extra=(-v "$tmp/restored:/restored:ro")
maven -Dtest=MigrationReadIT test
# 已有对象也须满足下载和材料解析的原名要求。答辩四列同时为空则合法。
sql <<'SQL'
UPDATE submission_record SET file_original_name=' ',ppt_original_name=NULL WHERE id=9001;
UPDATE submission_record SET ppt_path=NULL,ppt_hash=NULL,ppt_size=NULL,ppt_original_name=NULL WHERE id=9002;
SQL
job verify 1 'mode=verify rows=3 .* legacy=3 native=2 .* failed=2$'
grep -q '^row=9001 part=file failedAt=metadata$' "$tmp/job.log"
grep -q '^row=9001 part=ppt failedAt=metadata$' "$tmp/job.log"
# 额外的独立范围跨过 100 条分页边界。复用真实原生对象，无须再上传 101 份相同文件。
sql <<'SQL'
INSERT INTO sys_user (id, username, password, name, role, is_enabled)
SELECT 11000+seq, CONCAT('test_page_',seq), u.password, 'test', 'normal', 0
FROM seq_1_to_101 CROSS JOIN sys_user u WHERE u.id=4;
INSERT INTO submission_record (id,project_id,user_id,file_path,file_hash,file_size,file_original_name)
SELECT 11000+seq,9002,11000+seq,s.file_path,s.file_hash,s.file_size,s.file_original_name
FROM seq_1_to_101 CROSS JOIN submission_record s WHERE s.project_id=9002 AND s.user_id=4;
SQL
UPLOAD_DIR="$tmp/restored" MIGRATION_AFTER_ID=11000 MIGRATION_THROUGH_ID=11101 \
  job inventory 0 'mode=inventory rows=101 lastId=11101 legacy=0 native=101 .* failed=0$'
echo 'Migration PASS: backup, restore, rejection, copy, deduplication, verification, cutover and rollback.'
