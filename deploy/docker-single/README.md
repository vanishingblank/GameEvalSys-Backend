# Single-host Docker deployment

此文件夹用于在一台Linux服务器部署三个docker容器：

1. `mariadb`
2. `redis`
3. `backend`

## 快速开始

1. 复制env 模板:
   - `cp .env.example .env`
2. 设置redis、mariaDb、平台初始管理员密码等参数在： `.env`.
   - MariaDB 和 Redis 默认持久化到本地 `./data/mariadb`、`./data/redis`，可通过 `MARIADB_DATA_DIR`、`REDIS_DATA_DIR` 修改宿主机挂载目录。
   - ip2region 默认同时加载 `classpath:/ip2region/ip2region.xdb` 和 `classpath:/ip2region/ip2region_v6.xdb`，如需自定义路径请设置 `IP2REGION_XDB_PATHS`
3. 选择一个平台初始管理员的初始密码加密模式:
   - 明文方式: 取消 `APP_ADMIN_INIT_PASSWORD` 的注释并且赋值
   - 哈希加密方式 (推荐): 取消 `APP_ADMIN_INIT_PASSWORD_HASH`的注释并且赋值

***4. 启动服务:***
   - 在`deploy/docker-single` 路径下运行： 
   ``` bash
   docker compose --env-file .env up -d --build
   ```
### 若出现镜像拉取速度慢的情况
- 单独分别拉取以下镜像
~~~bash
docker pull eclipse-temurin:17-jre-alpine-3.22
docker pull  maven:3.9.9-eclipse-temurin-17
~~~

## 代码更改后docker镜像操作
- 修改了src 或 pom.xml
- 需要：重新 build
- 在`deploy/docker-single/`路径下
~~~ shell
docker compose -f docker-compose.yml up -d --build backend
~~~

## 若只更改spring boot配置文件
- 不需要 build
- 在`deploy/docker-single/`路径下
~~~ shell
docker compose -f docker-compose.yml restart backend
~~~

## 数据库备份与恢复

### 推荐方式: 逻辑备份

MariaDB 容器名是 `gameeval-mariadb`。建议在 `deploy/docker-single` 目录下执行备份，直接导出整个数据库到 SQL 文件：

```bash
docker compose exec -T mariadb sh -c 'mariadb-dump -uroot -p"$MARIADB_ROOT_PASSWORD" --single-transaction --routines --events --databases "$MARIADB_DATABASE"' > backup_$(date +%Y%m%d_%H%M%S).sql
```

说明:
- `-T` 用于关闭伪终端，确保导出的 SQL 可以正确重定向到宿主机文件。
- `--single-transaction` 适合在线备份，能减少对业务的影响。
- `--routines --events` 会把存储过程和事件调度器相关内容一并导出。
- 备份文件会保存在当前目录下，文件名类似 `backup_20260627_153000.sql`。

### 恢复备份

如果需要恢复某个 SQL 备份，可以执行：

```bash
cat backup_20260627_153000.sql | docker compose exec -T mariadb sh -c 'mariadb -uroot -p"$MARIADB_ROOT_PASSWORD" "$MARIADB_DATABASE"'
```

### 直接备份数据目录

因为 MariaDB 数据目录默认挂载到 `./data/mariadb`，所以也可以在停服后直接复制该目录作为物理备份。

- 适合整机迁移或快速留存当前状态
- 恢复时需要将目录原样放回 `MARIADB_DATA_DIR` 对应位置
- 这种方式要求备份前先停止 `mariadb` 容器，避免数据不一致


## Notes

- MariaDB schema runs automatically from `../shared/mariadb/01-schema.sql` on first database initialization.
- Redis bootstrap runs once via `../shared/redis/redis-init.sh`.
- MariaDB and Redis data are bind-mounted to local host directories configured by `MARIADB_DATA_DIR` and `REDIS_DATA_DIR`.
- Backend loads external config from `./backend/application-docker.yml`, so your `src/main/resources/application.yml` remains unchanged.
