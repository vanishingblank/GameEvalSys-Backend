# 备份与恢复演练记录（2026-12-23，隔离环境）

> 目的：验证 [backup-restore.md](./backup-restore.md) 中 MariaDB 逻辑备份/恢复与 Redis 持久化/恢复步骤在**隔离环境**可执行、可校验。
> 环境：本地 Docker 测试依赖，**不涉及生产环境或真实数据**。
> 演练时间：2026-12-23 19:17–19:22（Asia/Shanghai）。
> 说明：命令中的口令均通过容器环境变量或临时环境变量注入，本文不记录实际口令值；种子数据为合成数据。
>
> **与 B07 Schema 的关系**：演练时（2026-12-23 19:17）导入的 `deploy/shared/mariadb/01-schema.sql` 为 B07（#31）更新前版本（18 张表，尚未包含 `submission_record`/`submission_score` 等）；B07 完成后权威 schema 为 20 张表 + 事件（`CREATE EVENT`，不再执行 `SET GLOBAL event_scheduler`）。备份/恢复命令、参数与校验方法不变；合并后建议按新 schema 复演一次，或至少核对表数量为 20、事件与 `flyway_schema_history`（若已由 Flyway 管理）随备份恢复。

## 1. 演练环境与隔离边界

| 项 | 值 |
|---|---|
| MariaDB 测试容器 | `gameeval-test-mariadb`，镜像 `mariadb:11.4`（服务端 `11.4.14-MariaDB-ubu2404`），`127.0.0.1:13306 → 3306`，`event_scheduler=ON` |
| Redis 测试容器 | `gameeval-test-redis`，镜像 `redis:7-alpine`（`7.4.12`），`127.0.0.1:16380 → 6379`；默认配置（`appendonly no`，RDB 默认 save 规则）——仅作测试依赖，**不作为生产持久化依据** |
| 演练数据库 | `gameeval_backup_drill`（新建独立库；由演练时点的 `deploy/shared/mariadb/01-schema.sql` 改写库名导入，18 张表；B07 后权威 schema 为 20 表） |
| 共享测试库保护 | 演练全程未对 `gameeval_test` 执行写操作；演练结束后查询仍存在且为 20 张表（演练时点；B07 Flyway 随后在该库 baseline/V2 后另有 `flyway_schema_history`，共 21 张） |
| 临时演练目录 | `GameEvalSys-Backend/docs/operations/.drill-tmp/`（仅在演练期间存放备份文件、快照与 Redis 临时数据；结束后已删除） |
| 临时 Redis 容器 | `gameeval-backup-drill-redis`（127.0.0.1:16381）、`gameeval-backup-drill-redis-restore`（127.0.0.1:16382）、`gameeval-backup-drill-redis-empty`（127.0.0.1:16383），使用仓库 `deploy/shared/redis/redis.conf` 或空数据目录；结束后已删除 |

### 1.1 合成种子数据

在演练库导入 schema 后插入合成数据（无真实用户/凭据）：

- `sys_user`：3 个合成用户（`drill_admin` / `drill_scorer` / `drill_normal`，口令为不可用占位哈希）；
- `scoring_standard` 1、`scoring_indicator_category` 1、`scoring_indicator` 2；
- `project` 1、`project_group_info` 1、`project_group` 1、`project_scorer` 1；
- `reviewer_group` 1、`reviewer_group_member` 1；
- `scoring_record` 2、`scoring_record_detail` 4；
- `project_statistics_project_summary` 1；
- schema 内置 `sys_menu` 20、`sys_role_menu` 35。

## 2. MariaDB 备份与恢复

### 2.1 演练命令

```bash
cd GameEvalSys-Backend
set -euo pipefail
MDB=gameeval-test-mariadb
DRILL_DB=gameeval_backup_drill
DRILL_DIR=docs/operations/.drill-tmp
mkdir -p "$DRILL_DIR"

# 1) 创建演练库并导入仓库 schema（仅替换库名）
docker exec -i "$MDB" sh -c 'mariadb -uroot -p"$MARIADB_ROOT_PASSWORD"' \
  -e "DROP DATABASE IF EXISTS \`$DRILL_DB\`; CREATE DATABASE \`$DRILL_DB\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
sed -e "s/CREATE DATABASE IF NOT EXISTS gameeval$/CREATE DATABASE IF NOT EXISTS $DRILL_DB/" \
    -e "s/^USE gameeval;/USE $DRILL_DB;/" deploy/shared/mariadb/01-schema.sql \
  | docker exec -i "$MDB" sh -c 'mariadb -uroot -p"$MARIADB_ROOT_PASSWORD"'

# 2) 注入合成种子（此处略，见 §1.1）

# 3) 备份前快照：表数量、逐表行数、CHECKSUM TABLE、事件、routines/triggers
#    （通过 information_schema + CHECKSUM TABLE 生成 pre.snapshot.txt，输出见 §2.2）

# 4) 逻辑备份（容器内读取环境变量，不把口令写入命令历史/文件）
BACKUP="$DRILL_DIR/${DRILL_DB}_$(date +%Y%m%d_%H%M%S).sql.gz"
docker exec "$MDB" sh -c 'mariadb-dump -uroot -p"$MARIADB_ROOT_PASSWORD" \
  --single-transaction --quick --routines --events --triggers --hex-blob \
  --default-character-set=utf8mb4 --add-drop-database --databases "$1"' sh "$DRILL_DB" \
  | gzip > "$BACKUP"

# 5) 校验备份文件
gzip -t "$BACKUP"
sha256sum "$BACKUP"
gunzip -c "$BACKUP" | wc -l
gunzip -c "$BACKUP" | grep -c '^CREATE TABLE'
gunzip -c "$BACKUP" | tail -1

# 6) 模拟数据丢失
echo "DROP DATABASE \`$DRILL_DB\`;" \
  | docker exec -i "$MDB" sh -c 'mariadb -uroot -p"$MARIADB_ROOT_PASSWORD" -N -B'

# 7) 从 gzip 备份恢复（dump 含 DROP/CREATE DATABASE + USE，无需指定库名）
gunzip -c "$BACKUP" | docker exec -i "$MDB" sh -c 'mariadb -uroot -p"$MARIADB_ROOT_PASSWORD"'

# 8) 恢复后快照并与备份前快照 diff
#    （同步骤 3 生成 post.snapshot.txt；diff -u pre.snapshot.txt post.snapshot.txt）

# 9) 完整性与事件校验
docker exec "$MDB" sh -c 'mariadb-check -uroot -p"$MARIADB_ROOT_PASSWORD" --databases "$1"' sh "$DRILL_DB"
docker exec "$MDB" sh -c 'mariadb -uroot -p"$MARIADB_ROOT_PASSWORD" -D gameeval_backup_drill -e "SHOW CREATE EVENT update_project_status\G"'
```

### 2.2 备份前快照（摘要）

- 表数量：**18**；routines：0；triggers：0；事件：`update_project_status`，`ENABLED`，`EVERY 1 DAY`，DEFINER `root@localhost`。
- 逐表行数与 `CHECKSUM TABLE`：

| 表 | 行数 | CHECKSUM |
|---|---:|---:|
| project | 1 | 4182900106 |
| project_group | 1 | 3051545288 |
| project_group_info | 1 | 1653628721 |
| project_scorer | 1 | 1008496075 |
| project_statistics_group_summary | 0 | 0 |
| project_statistics_indicator_summary | 0 | 0 |
| project_statistics_project_summary | 1 | 1611251303 |
| project_statistics_scorer_distribution_summary | 0 | 0 |
| reviewer_group | 1 | 1286741551 |
| reviewer_group_member | 1 | 1008496075 |
| scoring_indicator | 2 | 648791087 |
| scoring_indicator_category | 1 | 60205765 |
| scoring_record | 2 | 4279224794 |
| scoring_record_detail | 4 | 2294288040 |
| scoring_standard | 1 | 2051121507 |
| sys_menu | 20 | 1249178082 |
| sys_role_menu | 35 | 1321954774 |
| sys_user | 3 | 3851295330 |

### 2.3 备份结果

| 项 | 结果 |
|---|---|
| 备份文件 | `gameeval_backup_drill_20261223_191745.sql.gz` |
| 压缩后大小 | 5,764 bytes |
| SHA-256 | `d294ba0f999875b4906f3f32b796d226e27225d5dd04533304a44606c41da6d3` |
| `gzip -t` | OK |
| 解压后行数 | 741 |
| `CREATE TABLE` 数 | 18 |
| 事件内容 | 已包含：`CREATE ... EVENT \`update_project_status\` ON SCHEDULE EVERY 1 DAY ...` 与 `DROP EVENT IF EXISTS` |
| 整库覆盖标记 | 已包含：`DROP DATABASE IF EXISTS \`gameeval_backup_drill\``、`CREATE DATABASE ...`、`USE \`gameeval_backup_drill\`` |
| 结尾 | `-- Dump completed on 2026-12-23 11:17:45`（UTC；CST 19:17:45） |

### 2.4 丢失模拟与恢复结果

| 步骤 | 命令/检查 | 结果 |
|---|---|---|
| 模拟数据丢失 | `DROP DATABASE gameeval_backup_drill` | 执行成功；`information_schema.tables` 中该库表数 = **0** |
| 恢复 | `gunzip -c "$BACKUP" \| mariadb -uroot -p"$MARIADB_ROOT_PASSWORD"` | 退出码 **0**，耗时 **3,659 ms** |
| 表数量 | 恢复后查询 | **18**（与备份前一致） |
| 行数 + CHECKSUM | 逐表 `SELECT COUNT(*)` + `CHECKSUM TABLE` 对比 | `diff -u pre.snapshot.txt post.snapshot.txt` 无差异 → **SNAPSHOT_MATCH=YES**（18 张表行数、校验和全部一致） |
| 事件 | `information_schema.EVENTS` + `SHOW CREATE EVENT update_project_status` | 事件存在且 `ENABLED`；定义体完整（按 `start_date`/`end_date` 更新 `project.status`） |
| 完整性 | `mariadb-check --databases gameeval_backup_drill` | 全部表 `OK` |
| 共享库保护 | 演练后查询 `information_schema.tables` | `gameeval_test` 仍为 20 张表（演练时点）；`gameeval_backup_drill` 18 张表 |

事件恢复后 `SHOW CREATE EVENT` 关键内容（节选）：

```sql
CREATE DEFINER=`root`@`localhost` EVENT `update_project_status`
ON SCHEDULE EVERY 1 DAY STARTS '2026-12-23 00:01:00'
ON COMPLETION NOT PRESERVE ENABLE DO BEGIN
    UPDATE project SET status = CASE
        WHEN NOW() < start_date THEN 'not_started'
        WHEN NOW() > end_date THEN 'ended'
        ELSE 'ongoing'
    END
    WHERE status <> CASE ... END;
END
```

结论：`mariadb-dump --single-transaction --routines --events --triggers --add-drop-database --databases` 的 gzip 备份可在独立演练库完整恢复表结构、数据、CHECKSUM 与事件定义；恢复耗时 3.7s（合成小数据，不代表生产规模）。

## 3. Redis 持久化与恢复

### 3.1 演练环境与配置

- 目的：验证仓库生产意向配置 `deploy/shared/redis/redis.conf`（`appendonly yes` + `appendfsync everysec` + RDB save 规则 + `dir /data`）在重启/数据目录恢复后能保留会话/缓存类键。
- 观察：`gameeval-test-redis` 作为测试依赖未挂载该配置，运行时 `appendonly=no`、`save=3600 1 300 100 60 10000`、`dir=/data`，仅用于测试；**演练不改变该容器配置**，另起临时容器使用仓库 `redis.conf`。
- 临时容器启动（源实例）：

```bash
cd GameEvalSys-Backend
SRC_DATA=docs/operations/.drill-tmp/redis-src-data
RST_DATA=docs/operations/.drill-tmp/redis-restore-data
DRILL_REDIS_PW='<temporary-drill-password>'
docker run -d --name gameeval-backup-drill-redis -p 127.0.0.1:16381:6379 \
  -v "$PWD/$SRC_DATA:/data" \
  -v "$PWD/deploy/shared/redis/redis.conf:/usr/local/etc/redis/redis.conf:ro" \
  redis:7-alpine redis-server /usr/local/etc/redis/redis.conf --requirepass "$DRILL_REDIS_PW"

# 写入 4 个合成键：会话字符串、refresh 哈希、用户会话键、带 TTL 的缓存
R() { docker exec gameeval-backup-drill-redis redis-cli -a "$DRILL_REDIS_PW" --no-auth-warning "$@"; }
R SET 'auth:session:drill-sid-1' '{"userId":9001,"role":"super_admin"}' EX 3600
R HSET 'auth:refresh:drill-sid-1' tokenHash drill_token_hash tokenId drill-jti
R SET 'auth:user:sessions:9001' 'drill-sid-1' EX 3600
R SET 'drill:cache:sample' 'cache-value' EX 600
R BGSAVE   # 等待 rdb_bgsave_in_progress:0
docker stop -t 20 gameeval-backup-drill-redis
cp -a "$SRC_DATA"/. "$RST_DATA"/
docker run -d --name gameeval-backup-drill-redis-restore -p 127.0.0.1:16382:6379 \
  -v "$PWD/$RST_DATA:/data" \
  -v "$PWD/deploy/shared/redis/redis.conf:/usr/local/etc/redis/redis.conf:ro" \
  redis:7-alpine redis-server /usr/local/etc/redis/redis.conf --requirepass "$DRILL_REDIS_PW"
```

### 3.2 演练结果

| 检查 | 结果 |
|---|---|
| 源实例配置 | `appendonly=yes`；`save=900 1 300 10 60 10000`；`dir=/data` |
| 写入键数 | `DBSIZE=4` |
| 持久化状态（停止前） | `loading:0`、`rdb_last_bgsave_status:ok`、`aof_enabled:1`、`aof_last_bgrewrite_status:ok`、`aof_last_write_status:ok` |
| 数据目录（优雅停止后） | `appendonlydir/` 存在；`dump.rdb` 333 bytes |
| 复制数据目录到新实例（16382） | `DBSIZE=4`、`loading:0`、`appendonly=yes` |
| 字符串会话键 | `auth:session:drill-sid-1` = `{"userId":9001,"role":"super_admin"}` |
| 哈希 refresh 键 | `auth:refresh:drill-sid-1` → `tokenHash=drill_token_hash`、`tokenId=drill-jti` |
| 用户会话键 | `auth:user:sessions:9001` = `drill-sid-1` |
| 缓存键与 TTL | `drill:cache:sample` = `cache-value`；TTL=596s（原 600s，随时间递减，说明 TTL 保留） |
| 空数据目录新实例（模拟数据目录丢失） | `DBSIZE=0` → 会话/缓存全部失效，用户需重新登录；**MariaDB 数据不受影响** |

结论：按 `redis.conf`（AOF+RDB）运行时，优雅停止后复制数据目录到新实例可恢复会话/缓存类键与 TTL；Redis 丢失仅影响运行态，不丢业务数据。演练未改变 `gameeval-test-redis` 的任何配置。

## 4. 演练局限与后续

- 本次为**本地单机 Docker 隔离环境**，验证的是备份/恢复命令与校验方法；未验证跨主机/异地备份传输、加密存储、生产规模数据恢复耗时与权限（应用账号/root 分离）。
- 未演练 MariaDB `mariadb-backup` 物理热备、binlog 时间点恢复（当前部署默认 `log_bin=0`，不支持 PITR）；如后续启用需单独演练。
- 未覆盖 upload-bff 文件存储与数据库的一致性恢复；正式恢复需与 upload-bff 侧协同。
- 未覆盖 Flyway 管理下的备份/恢复链路（演练时点为 B07 前，库中无 `flyway_schema_history`）；B07 合并后建议在隔离环境补充“备份（含 `flyway_schema_history`）→ 恢复 → 启动时校验/自动升级”的复演。
- 建议：在预生产环境按真实数据量复演一次，记录实际 RTO；每月/每季度抽检一份备份做隔离恢复验证。

## 5. 演练清理

- 删除临时 Redis 容器：`gameeval-backup-drill-redis`、`gameeval-backup-drill-redis-restore`、`gameeval-backup-drill-redis-empty`。
- 删除演练数据库：`DROP DATABASE IF EXISTS gameeval_backup_drill`（仅该库；`gameeval_test` 未触碰）。
- 删除临时目录：`docs/operations/.drill-tmp/`（含备份 `.sql.gz`、快照、种子 SQL、Redis 数据目录）。
- 保留：本记录与 [backup-restore.md](./backup-restore.md)（含脱敏后的命令与校验结果）。
