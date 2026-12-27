# 数据库备份、恢复与版本回退手册

> 适用仓库：`vanishingblank/GameEvalSys-Backend`（`GameEvalSys-Backend`）。
> 适用部署：`deploy/docker-single/`（单机 Compose）与 `deploy/lxc-multi-ct/`（LXC 多 CT）。
> 基线：2026-12-23；配合 B07（#31）的权威 Schema / Flyway 迁移机制使用（`FLYWAY_ENABLED` 默认 `true`；细节见 [database-migration.md](./database-migration.md) 与 [ADR-0002](../adr/0002-schema-authority-and-migrations.md)，以操作文档与 ADR 为准）。
> 实测演练记录见 [backup-restore-drill-2026-12-23.md](./backup-restore-drill-2026-12-23.md)。

## 1. 范围与安全声明

- 本手册覆盖 **MariaDB 备份/恢复**、**Redis 持久化与恢复**、**数据变更与版本回退限制**、**生产隔离要求**。
- **禁止在未确认目标环境的情况下执行恢复类命令**：`DROP DATABASE`、整库覆盖导入、`FLUSHDB/FLUSHALL` 均具破坏性。生产恢复必须有变更/事故记录、负责人确认与维护窗口。
- 演练只在**隔离环境**进行：使用 `deploy/test/` 的本地容器或独立的临时演练库/临时容器，不连接生产、不写入共享测试库（`gameeval_test`）。
- 文档中的 `<...>` 均为占位符；口令通过环境变量、`--defaults-extra-file` 或交互输入提供，**不要把真实密码写进命令历史、脚本、文档或仓库**。备份文件包含用户、评分、登录 IP 等敏感数据，需加密存储、限制访问并纳入备份保留策略。

## 2. 数据分级与备份对象

| 存储 | 内容 | 是否权威数据 | 备份要求 |
|---|---|---|---|
| **MariaDB**（`gameeval` 或 `DB_NAME`） | 用户（`sys_user`）、项目（`project`）、小组/评审组、打分标准/指标/分类、打分记录与明细、统计汇总表（4 张）、提交记录（`submission_record`，以及当前/迁移后的提交评分表）、AI 运行配置（`ai_settings`，含加密后的 API Key）、菜单与角色菜单（`sys_menu`/`sys_role_menu`）、事件 `update_project_status` | **是** | 必须定期逻辑备份；任何 Schema 变更、批量数据变更、版本升级前额外备份。`ai_settings` 含加密密钥材料，备份仍需按敏感数据加密存储与限制访问 |
| **Redis** | 会话/刷新令牌/黑名单/tokenVersion、在线索引、业务缓存、路由缓存、恶意重算任务状态 | **否**（运行态） | 按需快照以保留登录态/减少重建；**丢失不影响业务数据正确性**，但会导致全部用户重新登录 |
| **上传文件（upload-bff 侧）** | 学生提交的项目文件/PPT 本体（数据库仅保存 `/uploads/...` 路径、哈希、大小、原始文件名） | 由 upload-bff 管理 | **不在本仓库备份范围**；恢复数据库时需与 upload-bff 的文件备份/版本协调，否则会出现“记录存在但文件不可用” |
| **部署配置/密钥** | `.env`、外部配置、`JWT_SECRET`、`APP_SETTINGS_ENCRYPTION_KEY`、`FILE_RECEIPT_SECRET`、MariaDB/Redis 凭据、TLS 证书 | 配置资产 | 与数据库备份分开管理：加密离线保存/密钥管理系统，不放进数据库 dump，不提交到 Git。`ai_settings` 中的 API Key 密文依赖 `APP_SETTINGS_ENCRYPTION_KEY`（或回退的 `JWT_SECRET`）；恢复备份到主密钥不同的环境时，需在「AI 配置」界面重新填写 API Key |

> 数据库 dump **不包含** MariaDB 用户/授权（如 LXC 手工创建的 `gameeval` 应用用户）和操作系统级配置；重建数据库服务器后需按部署文档重新创建最小权限应用用户并恢复授权。

## 3. MariaDB 备份

### 3.1 备份策略建议

| 项 | 建议 |
|---|---|
| 全量逻辑备份 | 每日至少 1 次（低峰期），保留 7–14 天；每周/每月各保留一份更长周期（如 4–8 周 / 6–12 个月），按业务与合规要求调整 |
| 触发式备份 | 任何 Schema 迁移、版本发布、批量数据修复/导入、权限/账号批量变更前必须先备份并校验 |
| 异地副本 | 备份文件至少复制到与数据库主机不同的存储/介质，定期验证可读与可恢复 |
| 校验 | 每次备份后执行 `gzip -t`、`sha256sum`、检查 dump 完整性与事件/表数量；**每月/每季度在隔离环境做一次恢复演练**（参考演练记录） |
| RPO / RTO | 默认“每日全量”下 RPO ≈ 24 小时（丢失自上次备份后的写入）；如需更小 RPO，可提高备份频率或评估归档 binlog 做时间点恢复（当前部署默认未启用 binlog 归档，`@@log_bin=0`，不要假设可 PITR）。RTO 需按实际数据量实测恢复耗时后确认 |
| 执行方式 | 使用 `flock` 防止定时任务重叠；失败要有告警与日志，不能只看“文件存在” |

### 3.2 逻辑备份命令（推荐）

备份使用 `mariadb-dump`（MariaDB 11.4 镜像中 `mysqldump` 不可用），关键参数：

| 参数 | 作用 |
|---|---|
| `--single-transaction` | InnoDB 一致性快照，在线备份尽量不阻塞业务 |
| `--quick` | 流式读取，降低内存占用 |
| `--routines --events --triggers` | 包含存储过程/函数、事件（`update_project_status`）与触发器 |
| `--hex-blob` | 二进制列安全导出 |
| `--default-character-set=utf8mb4` | 避免中文/emoji 乱码 |
| `--add-drop-database --databases <db>` | 生成 `DROP DATABASE IF EXISTS` + `CREATE DATABASE` + `USE`，用于**同库名整库覆盖恢复**；若只需恢复到其他库名，不要加这两个参数，改为 `mariadb-dump ... <db>` 且导入到已创建的目标库 |

#### A. 单机 Docker Compose（`deploy/docker-single/`）

容器环境已注入 `MARIADB_ROOT_PASSWORD`、`MARIADB_DATABASE`（来自 `.env` 的 `DB_ROOT_PASSWORD`、`DB_NAME`），无需在命令行明文写密码：

```bash
cd deploy/docker-single
set -euo pipefail
BACKUP_DIR="${BACKUP_DIR:-/data/backup/mariadb}"   # 宿主机备份目录；建议 chmod 700
mkdir -p "$BACKUP_DIR"
umask 077
TS=$(date +%Y%m%d_%H%M%S)
FILE="$BACKUP_DIR/gameeval_${TS}.sql.gz"

docker compose exec -T mariadb sh -c 'mariadb-dump -uroot -p"$MARIADB_ROOT_PASSWORD" \
  --single-transaction --quick --routines --events --triggers --hex-blob \
  --default-character-set=utf8mb4 --add-drop-database --databases "$MARIADB_DATABASE"' \
  | gzip > "$FILE"

# 校验（三项都要通过）
gzip -t "$FILE"
gunzip -c "$FILE" | tail -1 | grep -q 'Dump completed' && echo 'dump footer: OK'
sha256sum "$FILE" > "$FILE.sha256"
ls -lh "$FILE" "$FILE.sha256"
```

> 备份文件名中的数据库名以实际 `DB_NAME` 为准（默认 `gameeval`）。若需备份到其他库名（用于异地/验证恢复），去掉 `--add-drop-database --databases` 并带上库名：`mariadb-dump ... "$MARIADB_DATABASE"`。

#### B. LXC 多 CT（原生 MariaDB，`CT-DB`）

在 `CT-DB` 上以具备备份权限的账号执行（推荐用 `--defaults-extra-file` 或 `~/.my.cnf`，避免密码进入命令行/历史）：

```bash
set -euo pipefail
BACKUP_DIR="${BACKUP_DIR:-/data/backup/mariadb}"
mkdir -p "$BACKUP_DIR"; umask 077
TS=$(date +%Y%m%d_%H%M%S)
DB="${DB_NAME:-gameeval}"

# 方式一：使用权限 600 的凭据文件（文件内容示例：[client] user=root password=<...>）
mariadb-dump --defaults-extra-file=/root/.backup-my.cnf \
  --single-transaction --quick --routines --events --triggers --hex-blob \
  --default-character-set=utf8mb4 --add-drop-database --databases "$DB" \
  | gzip > "$BACKUP_DIR/${DB}_${TS}.sql.gz"
```

若使用应用账号备份，需具备 `SELECT`、`LOCK TABLES`（`--single-transaction` 下 InnoDB 通常不需要）、`SHOW VIEW`、`TRIGGER`、`EVENT`、`RELOAD`/`PROCESS` 等相应权限（视对象而定）；更稳妥的是使用独立的备份账号或 root（仅本机 socket/受限来源）。

### 3.3 备份有效性校验（不要只看文件存在）

```bash
FILE=/data/backup/mariadb/gameeval_YYYYMMDD_HHMMSS.sql.gz
gzip -t "$FILE" && echo 'gzip: OK'
sha256sum -c "$FILE.sha256"
gunzip -c "$FILE" | grep -c '^CREATE TABLE'                 # 与当前库表数量对照（V10 为 28 张业务表，Flyway 另建历史表，合计 29 张）
gunzip -c "$FILE" | grep -c 'EVENT `update_project_status`' # 应 ≥1（--events）
gunzip -c "$FILE" | tail -1 | grep -q 'Dump completed'       # 防止截断
```

注意：

- 管道命令要开启 `set -o pipefail`，否则 `mariadb-dump` 失败时 `gzip` 仍可能生成一个“非空但无效”的文件。
- `--single-transaction` 不包含 `mysql` 系统库；如使用 LXC 手工应用用户，请另行保存建用户/授权 SQL（不放明文到仓库）。
- 小数据量/冷备份可考虑停 `mariadb` 后复制数据目录；但**热备份优先用逻辑备份**。若使用 `mariadb-backup`（物理热备），需确保数据目录与备份目录可用、版本一致，并按官方流程 `--prepare`；本仓库部署模板未预置其运维脚本，采用前需在演练环境验证。

### 3.4 定时备份与保留示例（宿主机 crontab）

```bash
# 每日 02:15 执行（路径按实际部署调整）；flock 防止重叠
15 2 * * * flock -n /run/lock/gameeval-mariadb-backup.lock /usr/local/bin/gameeval-mariadb-backup.sh >> /var/log/gameeval-mariadb-backup.log 2>&1
```

脚本要点：`set -euo pipefail`；`umask 077`；从 `deploy/docker-single/.env` 读取 `DB_NAME` 或直接使用容器环境；成功后写 `.sha256`，失败非零退出并触发告警；清理策略按天删除旧备份（如 `find "$BACKUP_DIR" -name 'gameeval_*.sql.gz' -mtime +14 -delete`，保留周期按需调整）；清理前确认最新备份校验通过，避免“把唯一好备份删掉”。

## 4. MariaDB 恢复

### 4.1 恢复前检查清单

- [ ] 明确恢复目标（环境、库名、备份时间点）与**数据丢失窗口**（备份时间之后写入的数据会丢失），获得负责人确认。
- [ ] 确认备份来自目标环境/兼容版本，并已通过 `gzip -t`、`sha256sum -c`、`Dump completed` 校验。
- [ ] 若可能，先对**当前状态**再做一次备份（即使当前数据异常，也保留现场）。
- [ ] 停止写入方：`backend` 服务（以及任何脚本/导出任务/其他连接该库的客户端），避免恢复过程中并发写。
- [ ] 确认磁盘空间足够（解压后的 SQL + 恢复期间 binlog/redo），确认 MariaDB 健康（`mariadb-admin ping`）。
- [ ] 通知相关用户/值班；生产恢复需记录开始/结束时间、执行人、备份文件哈希。

### 4.2 整库覆盖恢复（同库名，备份时使用了 `--add-drop-database --databases`）

#### Docker Compose（`deploy/docker-single/`）

```bash
cd deploy/docker-single
set -euo pipefail
BACKUP_FILE="${1:?usage: restore <backup.sql.gz>}"

# 1) 停止后端写入（Redis 可暂不处理；恢复后统一清理缓存/会话）
docker compose stop backend

# 2) 如当前库可连接，先留一份现场备份（可选但强烈建议）
#    （复用 §3.2 的备份命令输出到 emergency_$(date +%Y%m%d_%H%M%S).sql.gz）

# 3) 校验备份文件
gzip -t "$BACKUP_FILE"
# sha256sum -c "$BACKUP_FILE.sha256"

# 4) 恢复（dump 内已含 DROP DATABASE/CREATE DATABASE/USE，无需指定库名）
gunzip -c "$BACKUP_FILE" | docker compose exec -T mariadb sh -c 'mariadb -uroot -p"$MARIADB_ROOT_PASSWORD"'

# 5) 校验（见 §4.4）

# 6) 清理应用 Redis 会话/缓存（见 §5.4），再启动后端
docker compose start backend
# 启动时 Flyway 自动执行恢复库中尚未应用的迁移（若备份来自旧版本）；升级前应已备份且确认允许
```

#### LXC（`CT-DB` + `CT-APP`）

```bash
# 在 CT-APP 停止后端
docker stop gameeval-backend

# 在 CT-DB 执行恢复（使用有权限账号的凭据文件）
set -euo pipefail
gunzip -c /data/backup/mariadb/gameeval_YYYYMMDD_HHMMSS.sql.gz \
  | mariadb --defaults-extra-file=/root/.backup-my.cnf

# 校验（§4.4），清理 Redis 会话/缓存（§5.4），再在 CT-APP 启动后端
docker start gameeval-backend
```

### 4.3 恢复到不同库名 / 隔离环境验证

**切勿**把生产备份直接导入生产同名库来“验证”。推荐在隔离环境恢复验证：

- 方式 A（备份未带 `--databases`）：先创建目标库，再导入到目标库：
  ```bash
  mariadb -uroot -p -e "CREATE DATABASE gameeval_restore_check CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
  gunzip -c dump.sql.gz | mariadb -uroot -p gameeval_restore_check
  ```
- 方式 B（备份带 `--databases gameeval` 且含 `DROP DATABASE`）：**不要直接导入到原库名以外的生产实例**；在一次性隔离环境/临时容器中恢复，或先 `gunzip -c dump.sql.gz > dump.sql` 后仅对隔离副本做库名替换（`sed` 同时替换 `CREATE DATABASE`、`USE`、`DROP DATABASE`），确认替换后的 SQL 只指向演练库再执行。
- 隔离环境验证完成后清理临时库/容器；保留校验输出与演练记录。

### 4.4 恢复后校验

```bash
# 表数量与表清单（与恢复前的预期/备份对照）
docker compose exec mariadb sh -c 'mariadb -uroot -p"$MARIADB_ROOT_PASSWORD" -N -e "
  SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=\"gameeval\";
  SELECT EVENT_NAME, STATUS, INTERVAL_VALUE, INTERVAL_FIELD FROM information_schema.EVENTS WHERE EVENT_SCHEMA=\"gameeval\";
  SELECT @@event_scheduler;"'

# 逐表行数与 CHECKSUM（与备份前快照对照；演练记录中有示例）
docker compose exec mariadb sh -c 'mariadb-check -uroot -p"$MARIADB_ROOT_PASSWORD" --databases gameeval'

# 事件定义（需要 -D 选择库）
docker compose exec mariadb sh -c 'mariadb -uroot -p"$MARIADB_ROOT_PASSWORD" -D gameeval -e "SHOW CREATE EVENT update_project_status\G"'
```

验收通过标准：

- 表数量、关键表行数、`CHECKSUM TABLE` 与备份时快照一致；`mariadb-check` 全部 `OK`。
- 事件 `update_project_status` 存在且状态 `ENABLED`；`@@event_scheduler=ON`（Docker 通过 `--event-scheduler=ON`；LXC 需服务配置开启）。
- 应用账号能连接并读写（`gameeval` 用户授权存在）；后端启动成功，`/admin/monitor/health` 或实际业务只读接口正常（使用测试/管理员账号，勿在生产随意造数）。
- Redis 已按 §5.4 清理/重建，避免旧会话与旧缓存指向恢复前的数据；如恢复了更早的备份，登录态应要求重新登录。
- 恢复 V10 及后续备份时，核对项目的答辩材料提交方式和历史附件，允许只含项目文件的作业。
- 启动后检查后端日志中的 Flyway 迁移记录（`Successfully applied`/`Schema is up to date`）与迁移版本，确认无失败/校验不匹配（`validate-on-migrate=true`）；当前版本的 `gameeval` 共 **29** 张表（28 张业务表及 `flyway_schema_history`）。启动到 V10 后，历史表包含 V1 及 V2–V10 的成功记录，从旧版本恢复时 Flyway 会追加待迁移版本；若备份含 `ai_settings`，还需保持 `APP_SETTINGS_ENCRYPTION_KEY`（或回退的 `JWT_SECRET`）与备份时一致，否则需在超管「AI 配置」界面重新填写 API Key。若失败，按 [database-migration.md](./database-migration.md) §7 的失败恢复处理（修复根因 → `flyway repair` 清理失败记录 → 重跑幂等迁移；或从迁移前备份恢复），不要重复强制迁移或手工改历史表。
- 如数据恢复涉及统计/恶意标记：汇总表在备份中已恢复；若担心与明细不一致，可在低峰期触发一次汇总/恶意标记重建（见 §6.2），不要手工改汇总表。

### 4.5 单表/局部恢复与常见问题

- 单表误删/误改：优先从最近备份恢复到临时库，比对后通过受控 SQL 回补；涉及外键与汇总表时需评估级联影响，由 DBA/负责人复核。不要直接把整库备份导入生产来“只恢复一张表”。
- 恢复报错 `Access denied`：检查账号/密码来源与授权；LXC 重建后需重新创建应用用户并授权。
- 恢复后应用报错/数据不一致：确认恢复到的是**正确库名**、`event_scheduler` 已开启、Redis 缓存/会话已清理；查看后端日志与 `mariadb-check`。
- 字符乱码：确认备份与导入均使用 `--default-character-set=utf8mb4`，库/表为 `utf8mb4` + `utf8mb4_unicode_ci`。

## 5. Redis 持久化与恢复

### 5.1 定位与持久化配置

Redis 只保存**运行态**数据（会话、刷新令牌、黑名单、tokenVersion、在线索引、缓存、路由缓存、恶意重算任务状态），不是业务数据权威来源：

- **丢失 Redis 的影响**：所有用户需重新登录（会话/刷新记录消失；JWT 校验还要求 Redis 会话存在，见 `RedisToken`）；业务缓存/路由缓存自动回源重建；在线用户列表重建；正在进行的恶意重算任务状态丢失（数据库数据不受影响，统计汇总表是派生数据，必要时重建）。
- **部署配置**：`deploy/shared/redis/redis.conf`（与 `deploy/lxc-multi-ct/ct-redis/redis.conf` 内容一致，2026-12-23 实测 `diff` 为空）：
  - `appendonly yes` + `appendfsync everysec`（AOF，最多约 1 秒数据窗口）
  - RDB：`save 900 1`、`save 300 10`、`save 60 10000`
  - `dir /data`；Docker 单机将 `${REDIS_DATA_DIR:-./data/redis}` 挂载到 `/data`。
- **实际挂载确认**：`deploy/docker-single/docker-compose.yml` 将 `../shared/redis/redis.conf` 挂到 `/usr/local/etc/redis/redis.conf` 并以该配置启动；LXC 按 `deploy/lxc-multi-ct/README.md` 使用 `ct-redis/redis.conf`。**`deploy/test/docker-compose.yml` 的测试 Redis 没有挂载该配置，AOF 默认关闭**，仅用于测试且数据可丢弃（不要据此判断生产持久化行为）。

运行时确认（Docker 单机示例）：

```bash
docker compose exec redis sh -c 'redis-cli -a "$REDIS_PASSWORD" CONFIG GET appendonly save dir'
docker compose exec redis sh -c 'redis-cli -a "$REDIS_PASSWORD" INFO persistence' | grep -E '^(loading|rdb_last_bgsave_status|aof_enabled|aof_last_write_status|aof_last_bgrewrite_status):'
```

预期：`appendonly=yes`、`save=900 1 300 10 60 10000`、`dir=/data`、`aof_enabled:1`；异常时先修复配置/权限再依赖持久化。

> `APP_REDIS_USER` / `redis-init.sh` 的 ACL 用户是运行时通过 `ACL SETUSER` 创建的，不随 RDB/AOF 持久化；Redis 重启后该可选 ACL 用户会消失（当前后端使用默认用户 + `REDIS_PASSWORD`，不依赖该 ACL 用户）。如未来改用 ACL 用户，请配置 `aclfile` 或重启后重新执行初始化，并在部署文档中同步。

### 5.2 备份 Redis（可选，用于保留会话/减少重登）

仅在需要保留登录态/在线数据时做；业务正确性不依赖它。

```bash
# Docker 单机（deploy/docker-single）
docker compose exec redis sh -c 'redis-cli -a "$REDIS_PASSWORD" BGSAVE'
# 等待 rdb_bgsave_in_progress:0 且 rdb_last_bgsave_status:ok
docker compose exec redis sh -c 'redis-cli -a "$REDIS_PASSWORD" INFO persistence' | grep -E 'rdb_last_bgsave_status|rdb_bgsave_in_progress'

# 停止 redis（优雅退出会刷新 AOF），再复制数据目录；保证 RDB 与 AOF 来自同一时刻
docker compose stop redis
cp -a ./data/redis /data/backup/redis/redis_$(date +%Y%m%d_%H%M%S)   # 实际数据目录以 REDIS_DATA_DIR 为准
chmod -R go-rwx /data/backup/redis
docker compose start redis
```

- 备份目录应包含 `dump.rdb` 与 `appendonlydir/`（若存在）；两者需成对保存，避免只恢复旧 RDB 而遗留新 AOF（Redis 启动时优先加载 AOF）。
- 也可用 `redis-cli --rdb <file>` 触发 RDB 传输；恢复时放入 `dir` 并确保无冲突 AOF。
- 保护：Redis 快照包含会话令牌/用户数据，按敏感备份管理（`umask 077`、加密、访问控制）。

### 5.3 恢复 Redis

1. 停止 `backend` 与 `redis`（避免恢复期间写入；`docker compose stop backend redis`）。
2. 清空/替换数据目录内容为备份副本（`dump.rdb` 与 `appendonlydir/` 需匹配；权限保持 Redis 进程可读写，镜像内通常为 uid/gid 999，实测演练容器中 `appendonlydir/` 为 `999:1000`）。
3. 启动 `redis`，确认 `PING`、`DBSIZE`、`INFO persistence`（`loading:0`、`aof_enabled:1`）、抽查关键键（`auth:*` 会话/缓存）。
4. 启动 `backend`；如数据库已回滚而 Redis 未清理，执行 §5.4。

演练验证（2026-12-23）：使用仓库 `deploy/shared/redis/redis.conf` 启动临时容器写入 4 个键（字符串/哈希/带 TTL 缓存），`BGSAVE` 后优雅停止，复制数据目录到新容器，恢复后 `DBSIZE=4`，会话字符串、`refresh` 哈希字段、用户会话键与缓存值全部存在，缓存 TTL 保持（600s → 596s），`loading:0`、`aof_enabled:yes`；空数据目录新实例 `DBSIZE=0`（模拟数据目录丢失 → 全部会话失效）。详见演练记录。

### 5.4 数据库恢复后的 Redis 清理（必须）

若 MariaDB 被恢复到较早时间点，而 Redis 仍保留恢复后的会话/缓存，可能出现：角色/权限与实际用户数据不一致、路由缓存过期、项目/统计缓存指向已回滚数据、旧会话仍可访问。因此**恢复 MariaDB 后必须清理应用 Redis 数据**：

```bash
# 仅在应用专用 Redis 实例/DB 上操作；确认 REDIS_DATABASE（默认 0）与部署一致
docker compose exec redis sh -c 'redis-cli -a "$REDIS_PASSWORD" -n 0 FLUSHDB'
```

- `FLUSHDB` 只清当前 DB；**禁止 `FLUSHALL`**，也禁止对共享 Redis（例如同时承载其他系统/测试的实例）执行清库。
- 若希望只清会话/缓存而不影响其他键：按前缀删除（`auth:*`、`project:*`、`scoring:*`、`overview:*`、`statistics:*`），但需确认没有其他系统共用这些前缀；清 `auth:*` 会强制所有用户重新登录并重置路由版本/在线索引。
- 清理后用户需要重新登录；前端会按登录/刷新流程重新获取 `/auth/me` 与 `/auth/routes`；后端缓存自动回源重建，亦可等待定时预热或手动触发业务请求。

## 6. 数据变更与版本回退限制

### 6.1 Schema 变更与迁移

- 权威 Schema 与版本化迁移由 **B07（#31）** 统一管理；禁止直接对生产库执行临时 DDL。当前机制：`deploy/shared/mariadb/01-schema.sql` 是全新安装权威 schema，依次包含建库头部、V1 原文与 V3+ 片段。后端启动时 Flyway 11.8.2 执行待迁移版本。V3 的 AI 运行、调用与预算表、V4 的评分分档列、V5 的报告表及运行租约字段、V6 的互评名单及个人归属随业务数据一起备份与恢复，数据以备份时间点为准。旧版本备份恢复后，按目标版本应用待迁移文件。详见 [迁移手册](./database-migration.md) 与 [ADR-0003](../adr/0003-install-schema-increments.md)。
- **报告恢复与个人数据保护**：冻结快照含报告别名到内部 ID 的映射。对备份、临时恢复库和下载件限制访问及留存，避免在日志或工单中输出快照。恢复后的首次启动保持 `AI_REPORT_ENABLED=false`，避免备份中的历史队列再次外呼。启用前核对任务终态、未知用量和备份之后供应商已计量的调用。参见 [停用与收尾](../../deploy/README.md#停用与收尾)。
- **备份/恢复与 Flyway 的交互**：备份包含 `flyway_schema_history` 表（若该库已由 Flyway 管理），恢复后首次启动时 Flyway 会自动将库升级到当前应用版本所需的最新迁移（例如恢复的是旧版本备份）；恢复旧备份并启动前应确认允许该升级并保留升级前备份。若需运行**旧版本应用**，必须保证旧版本与当前 Schema 兼容，或同时回退到与旧应用匹配的 Schema/备份；不要用 `FLYWAY_ENABLED=false` 长期绕过迁移。
- 任何迁移前：完整备份（§3）+ 在旧版 Schema 的副本/隔离环境演练升级 + 记录迁移版本与校验结果。
- 迁移应遵循**向前兼容/扩展-收缩**原则：先新增（可空列/新表/新索引），发布兼容代码并回填，确认无回滚需求后再收缩（删除旧列/改类型/重命名）。破坏性变更（DROP/RENAME/类型收窄/修改约束）必须单独评审、设置更长的备份保留与明确回滚方案。
- 迁移失败/升级中断：先停止写入、保留现场，按 [database-migration.md](./database-migration.md) §7 处理（定位根因 → `flyway repair` 清理失败记录 → 重跑失败的幂等迁移，或从迁移前备份恢复并回退镜像）；不要在未确认状态时重复执行半套 DDL 或手工修改 `flyway_schema_history`。

### 6.2 应用版本回退

> Flyway 交互提示：当前应用版本默认 `FLYWAY_ENABLED=true`。**向前**升级/恢复旧备份后启动新应用会自动迁移到新版本；**向后**回退应用时，若旧版本不认识新 Schema（含新增列/表通常可兼容，但删除/重命名/类型收窄不兼容），必须同时回退 Schema/备份。Flyway 社区版不提供自动向下迁移，不要依赖“回滚迁移脚本”。

- **代码回退不会回滚数据库**：回退后端镜像/jar 到旧版本时，数据库仍停留在新 Schema/新数据格式。因此旧版本必须与当前 Schema 兼容（这正是扩展-收缩与兼容性测试的原因）。
- 发布/回退前保留：上一已验证版本的可部署产物（镜像 tag 或构建产物）、对应配置、发布前数据库备份（§3）与 Redis 快照（可选）。
- 推荐回退顺序：
  1. 停止后端（`docker compose stop backend` / `docker stop gameeval-backend`），避免旧代码与新 Schema 冲突写入；
  2. 若旧版本与当前 Schema 兼容：直接切回旧镜像/产物启动；若**不兼容**：恢复发布前数据库备份（丢失发布后的写入，需负责人确认）并清理 Redis（§5.4）；
  3. 启动后做只读冒烟（登录/项目列表/统计/监控健康），检查日志；记录回退原因、时间、备份哈希与数据丢失窗口。
- 不应假设“回退代码即可恢复数据”：数据修复/恢复是独立决策，需评估备份时间点、数据丢失窗口与外部系统（upload-bff 文件、已发送通知/导出文件等）副作用。
- 上传文件与数据库分开：数据库回滚不会回滚 upload-bff 中已上传文件；回滚后可能出现孤儿文件或记录指向文件缺失，需与 upload-bff 侧协调处理，不要手工改 `submission_record.file_path` 绕过校验。

### 6.3 数据修复与手工变更

- 生产数据修复必须先备份、写清楚影响行数与条件、在隔离副本验证 SQL，再在维护窗口执行；保留执行记录与结果校验（影响行数、抽样核对、校验和）。
- 统计汇总表（`project_statistics_*`）是派生数据：优先通过重建服务/接口/启动回填恢复一致性，不要只手工改汇总表。
- 禁止在未确认环境的情况下执行 `UPDATE/DELETE` 全表或 `TRUNCATE`；禁止直接修改 `sys_user` 密码哈希/角色而不评估会话撤销（应通过应用接口或按用户服务逻辑同时 `bumpTokenVersion` + 清理会话）。

## 7. 生产隔离与安全要求

- **环境隔离**：生产与测试/开发使用独立的 MariaDB 实例/库、Redis 实例/DB、凭据与网络；`deploy/test` 与测试脚本中的本地默认口令仅用于隔离容器，禁止复用到任何共享或生产环境。
- **最小暴露**：`deploy/docker-single/docker-compose.yml` 模板已将 MariaDB 仅绑定宿主机回环 `127.0.0.1:13306:3306`；如生产确需远程访问数据库，请显式改为内网地址并配置防火墙/安全组/VPN，禁止直接暴露公网；Redis 不应暴露公网，必须设置强 `REDIS_PASSWORD`。`protected-mode yes` 不能替代网络隔离与鉴权。
- **最小权限**：生产应用使用独立应用账号（仅授权业务库所需权限），root 仅用于初始化/运维；备份账号与日常应用账号分离。
- **凭据管理**：`.env` 权限 600、不入库；`JWT_SECRET`、`FILE_RECEIPT_SECRET`、数据库/Redis 口令使用强随机值并定期轮换（轮换 JWT 密钥会使全部 Access Token 失效，需评估）；备份/快照加密存储并限制访问；文档/工单/聊天中不粘贴真实凭据。
- **历史凭据轮换**：公开仓库历史提交/旧版文档中曾出现过的测试库地址与口令（旧 MariaDB/Redis 口令等）必须由仓库所有者/运维在对应环境**立即轮换**；文档脱敏仅阻止继续扩散，**不等于轮换完成**。轮换后确认旧口令无法再连接，更新 `.env`/密钥管理，并检查是否曾复用到其他环境；若旧口令曾用于共享或生产环境，按凭据泄露事件评估访问日志审计与会话吊销。
- **恢复演练隔离**：演练使用独立演练库（如 `gameeval_backup_drill`）与临时容器，不触碰 `gameeval_test` 之外的共享库；演练后清理临时库/容器，保留命令与输出记录（见演练记录）。生产恢复不得以“演练”为名直接在生产执行 `DROP`/导入。
- **备份保留与销毁**：按合规要求保留与到期销毁；销毁前确认新备份可用；敏感备份（含用户/评分/IP）按个人信息保护要求管理。

## 8. 快速命令卡（Docker 单机，`deploy/docker-single/`）

```bash
# 备份（整库覆盖包）
docker compose exec -T mariadb sh -c 'mariadb-dump -uroot -p"$MARIADB_ROOT_PASSWORD" --single-transaction --quick --routines --events --triggers --hex-blob --default-character-set=utf8mb4 --add-drop-database --databases "$MARIADB_DATABASE"' | gzip > /data/backup/mariadb/gameeval_$(date +%Y%m%d_%H%M%S).sql.gz

# 校验
gzip -t FILE && gunzip -c FILE | tail -1 | grep -q 'Dump completed' && echo OK

# 恢复（先停 backend；整库覆盖；确认目标环境！）
docker compose stop backend
gunzip -c FILE | docker compose exec -T mariadb sh -c 'mariadb -uroot -p"$MARIADB_ROOT_PASSWORD"'
docker compose exec mariadb sh -c 'mariadb-check -uroot -p"$MARIADB_ROOT_PASSWORD" --databases gameeval'

# 清理应用 Redis DB（应用专用实例；禁止 FLUSHALL）
docker compose exec redis sh -c 'redis-cli -a "$REDIS_PASSWORD" -n 0 FLUSHDB'
docker compose start backend

# Redis 持久化状态
docker compose exec redis sh -c 'redis-cli -a "$REDIS_PASSWORD" INFO persistence' | grep -E '^(loading|rdb_last_bgsave_status|aof_enabled|aof_last_write_status):'
```

## 9. 相关文档

- 演练记录：[backup-restore-drill-2026-12-23.md](./backup-restore-drill-2026-12-23.md)
- 部署总览：`deploy/README.md`；单机：`deploy/docker-single/README.md`；LXC：`deploy/lxc-multi-ct/README.md`；共享资产：`deploy/shared/README.md`
- 架构与缓存/认证语义：`ARCHITECTURE.md` §5–§8
- Schema 与迁移：`docs/adr/0002-schema-authority-and-migrations.md`（B07 #31）
- 历史备份文档：`docs/db-backup.md`（旧版，以本手册为准）
