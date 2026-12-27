# 作业对象存储与切换手册

上传服务和 Java 共用一个私有桶，通过各自的账号访问。默认仍为 `local`。两端切换到 `s3` 后，新作业不再依赖跨容器共享的上传目录。已有作业默认从只读挂载读取。要解除原件挂载，按下方[单机全量迁移](#单机全量迁移)执行。

## 选择依据

| 方案 | 对本项目的影响 | 建议 |
| --- | --- | --- |
| [RustFS 1.1.0](https://github.com/rustfs/rustfs/releases/tag/1.1.0) | 单容器自托管，镜像带管理客户端。发行说明仍列有部分 S3 兼容性和批量删除问题 | 校内单机首选试点，固定镜像摘要，升级时重跑真实用例 |
| [MinIO 社区版](https://github.com/minio/minio) | 官方仓库于 2026-04-25 归档，社区仓库已只读 | 已有实例可单独验收，新增部署不选它作基线 |
| [SeaweedFS](https://github.com/seaweedfs/seaweedfs/wiki/Quick-Start-with-weed-mini) | 单机可用 weed mini，亦提供文件系统和卷管理能力 | 需要统一文件系统或已有运维经验时再评估 |
| 已有托管 S3 服务 | 可复用现有运维、容灾和访问控制。需确认学校允许的存储地区、出网费用与大文件带宽 | 有合适的托管服务时优先复用，直接配置两端即可 |

选型基于部署与维护成本。只验证了表中 RustFS 的必要操作，没有做供应商性能排名。单机单卷仍有主机故障风险。要求跨机容灾时需选择具备相应保障的服务或独立建设冗余和异地备份。

## 数据与失败边界

1. 浏览器仍使用现有上传 API。upload-bff 校验直传文件，或在 `TEMP_DIR` 保存分片和会话、合并并校验，随后用 AWS SDK 的 path-style `PutObject` 写入。单次写入带 SHA-256 校验和。分片由应用处理，未采用 S3 Multipart。保留默认 500 MiB 上限，配置不得超过单次 PUT 和 Java 的 5 GiB 上限。
2. PUT 成功后才签发回执。存储不可用时返回 503，不回退本地，已上传分片可重试。临时目录仍需持久化，分片合并峰值约为在合并文件大小之和的两倍，另加未完成会话和余量。当前建议一个 BFF 实例，多实例需另行处理会话路由和并发。
3. Java 验签、校验归属与提交限制，沿用 `submission_record.file_path` 和 `ppt_path`。对象路径格式为 `/uploads/objects/v1/YYYY/MM/DD/upload_YYYYMMDD_<32位随机十六进制串>.<扩展名>`。去掉 `/uploads/` 即桶内键。数据库、回执和浏览器均无需保存桶地址或访问凭证。保留整个 `/uploads/objects/` 命名空间，禁止回退到同名磁盘文件。
4. 下载先校验用户权限。下载和 AI 解析通过同一读取层取回对象，在 Java 临时目录按记录大小限量落盘，验证大小与 SHA-256 后再读取。正常结束或异常时清理，预留并发文件的临时空间并监控异常退出遗留。附件不可用时下载返回 404，AI 材料读取失败。关闭 AI 也要保留下载所需配置。
5. PUT、回执和数据库提交分开完成。网络超时、学生未点提交、覆盖提交都可能留下未引用对象。数据库仍只保存当前版本，提交次数照常累加。两端业务账号没有删除权限。**不要给整个前缀配置按文件年龄删除的规则**。

## 单机首次部署

适用于两个仓库位于同一台 Docker 主机、已按各自手册配置业务 `.env` 的场景。以下命令从两个仓库的共同父目录运行。用新的仓库外私有目录保管凭据。部署前清除同名环境变量，避免 Shell 覆盖文件。勿将解析后的 Compose 配置输出到日志。

```bash
export STORE_DIR="$HOME/.gameeval-storage"
(
  cd GameEvalSys-Backend/deploy/rustfs
  ./generate-env.sh "$STORE_DIR"
  docker compose --env-file "$STORE_DIR/admin.env" up -d --wait rustfs
  docker compose --env-file "$STORE_DIR/admin.env" run --rm provision
)
```

仅在全新实例执行一次初始化。已有桶会停止初始化。若中途失败，保留凭据，由管理员核对桶、策略和账号后补齐。以后重启仅执行上面的 `up`。私有网络 `gameeval-storage_storage` 由该 Compose 项目创建，勿更改项目名。数据持久化在命名卷 `gameeval-storage_objects`。不映射宿主机端口，控制台关闭。管理凭据仅供存储管理员使用。

**已有作业并计划全量迁移时，初始化桶后直接跳至[单机全量迁移](#单机全量迁移)，暂不执行下面的启动命令。**

若采用双读，先更新所有 Java 实例并核对旧作业下载，再更新 BFF。不要在读端升级完成前放开 S3 写入。将以下文件参数保留在今后的每一次业务服务重建命令中。

```bash
(
  cd GameEvalSys-Backend/deploy/docker-single
  docker compose --env-file .env --env-file "$STORE_DIR/reader.env" \
    -f docker-compose.yml -f compose.rustfs.yml up -d --build backend
)
(
  cd GameEvalSys-Frontend/deploy/manual
  docker compose --env-file .env --env-file "$STORE_DIR/writer.env" \
    -f docker-compose.yml -f compose.rustfs.yml up -d --build
)
```

双读阶段保留原 `UPLOAD_DIR` 挂载。若历史数据在前端命名卷，需将同一卷通过 external volume 只读挂到 Java 容器的 `/uploads`，或将其完整备份后复制到既有只读挂载源并核对哈希。两个部署模板的默认本地目录并不互通。

### 外部 S3 或 LXC

不需要运行上述存储容器或加载 `compose.rustfs.yml`。为后端（单机或 `lxc-multi-ct/ct-backend`）和 BFF 分别提供独立的第二个 `--env-file`。开通专用的私有桶，禁匿名访问。须支持 path-style、SigV4、带 SHA-256 的 PUT 和带 Content-Length 的 GET。跨主机使用受信 HTTPS，按内网策略开放 S3 API。当前使用长期密钥，轮换时先创建替代账号，验证新账号后再停旧账号。

| 配置 | 要求 |
| --- | --- |
| `SUBMISSION_STORAGE` | 缺省 `local`。Java 设为 `s3` 后同时读取本地与对象，BFF 设为 `s3` 后写入对象 |
| `SUBMISSION_LEGACY_STORAGE` | 仅 Java，默认 `local`。全量迁移后可设 `s3`，要求 `SUBMISSION_STORAGE=s3`，此时拒收新的本地回执 |
| `SUBMISSION_S3_ENDPOINT` | 服务根地址，无路径、查询、用户名或密码。内置部署用私有网络的 `http://rustfs:9000` |
| `SUBMISSION_S3_REGION`、`SUBMISSION_S3_BUCKET` | 两端一致，模板为 `us-east-1`、`gameeval-submissions`。不得将已有引用直接切到空桶 |
| `SUBMISSION_S3_ACCESS_KEY`、`SUBMISSION_S3_SECRET_KEY` | BFF 仅 `s3:PutObject`，Java 仅 `s3:GetObject`，资源均限定为 `arn:aws:s3:::<桶名>/objects/v1/*` |

## 单机全量迁移

适合已有作业的 `docker-single` + `deploy/manual` 站点。数据量小时建议一个维护窗口内停写，完成下面的全量迁移后再恢复业务。只把新文件写入桶时可以继续使用上节双读部署。

**迁移范围**为 `submission_record` 当前每条记录的项目文件及非空答辩附件。已覆盖的提交只保留当前版本。没有数据库引用的上传、待提交回执、分片和回调队列不作为作业导入，保留在备份及原卷中。不要清空旧卷。此存储变更没有新增数据库版本，旧站落后的 Flyway 版本仍按[数据库迁移手册](../../docs/operations/database-migration.md)单独处理。

### 窗口前准备

在原部署目录保存好旧镜像标签，再仅构建新镜像。保持原有服务运行，暂不重建。不要把压缩包直接解到正在服务的目录，避免覆盖部署配置。

```bash
(cd GameEvalSys-Backend/deploy/docker-single && docker compose --env-file .env build backend)
(cd GameEvalSys-Frontend/deploy/manual && docker compose --env-file .env build)
```

### 停写与备份

1. 核对 Compose 项目名、实际挂载和 `UPLOAD_DIR`。以下以原上传服务的 `/app/uploads` 为权威源。管理员从正在使用的部署位置执行，保留原项目名与环境，避免重建出空库或空卷。先完成隔离验收、初始化新桶、构建新镜像，保留上个版本及配置。确认两端 JWT 和回执密钥匹配，密钥不得写入镜像或迁移包。
2. 对外开启维护，禁止新上传、提交和评分。等待在途提交、后台任务结束，未提交的本地回执必须在维护前完成提交，否则切换后须重新上传。停止旧 BFF 和所有 Java 实例，保持数据库可读。暂停其他写入者，直至完成切换。为数据库、Redis、原附件、上传会话和已有桶保留同一恢复点，参见[备份与恢复](../../docs/operations/backup-restore.md)。将部署配置和 IAM 凭据另行加密保存。
3. 对默认容器名和挂载，以下示例从共同父目录备份到新的私有目录。若实际路径不同按现场调整。运行前检查容量，保留独立加密副本，并在隔离环境完成恢复验证。旧文件已在宿主机时可以直接将 `UPLOAD_DIR` 指向经校验的恢复副本。

```bash
set -euo pipefail
umask 077
export STORE_DIR="$HOME/.gameeval-storage"
export BACKUP_DIR="$HOME/gameeval-$(date -u +%Y%m%dT%H%M%SZ)"
mkdir "$BACKUP_DIR"
mkdir "$BACKUP_DIR/uploads" "$BACKUP_DIR/temp"
docker cp gameevaluate-upload-bff:/app/uploads/. "$BACKUP_DIR/uploads/"
docker cp gameevaluate-upload-bff:/app/temp/. "$BACKUP_DIR/temp/"
docker exec gameeval-mariadb sh -ec '
  export MYSQL_PWD="$MARIADB_ROOT_PASSWORD"
  exec mariadb-dump -uroot --single-transaction --routines --events --triggers --hex-blob "$MARIADB_DATABASE"
' > "$BACKUP_DIR/db.sql"
test -s "$BACKUP_DIR/db.sql"
(
  cd "$BACKUP_DIR"
  tar -cf files.tar uploads temp
  sha256sum files.tar db.sql > SHA256SUMS
  sha256sum -c SHA256SUMS
)
export UPLOAD_DIR="$BACKUP_DIR/uploads"
```

### 复制、回读与切换

数据库管理员提供仅对目标库 `submission_record` 有 SELECT 权限的临时账号。将以下三项写入仓库外 `$STORE_DIR/migration-db.env`，权限 0600。默认主机名为 `mariadb`，库名按现场替换。不要在 URL 中嵌入凭据。迁移容器与业务库使用同一 Compose 网络，数据库凭据仅注入一次性容器。

```dotenv
MIGRATION_DB_URL=jdbc:mariadb://mariadb:3306/gameeval
MIGRATION_DB_USER=<只读用户名>
MIGRATION_DB_PASSWORD=<由密钥管理系统提供>
```

**建议在停写前准备好上述账号并运行离线预检**。从两仓库共同父目录执行，使用与上线相同的 Shell 环境。要求 Python 3、Docker Compose 2.24.4+ 和内置 RustFS 的四份环境文件。不要自行打印完整的 Compose 渲染结果。

```bash
export STORE_DIR="$HOME/.gameeval-storage"
python3 GameEvalSys-Backend/deploy/rustfs/preflight.py
```

预检仅在内存中核对最终生效的签名、存储读写账号、桶、网络及迁移目标库，不停服、不查询数据库和对象。退出码 1 表示配置冲突，2 表示缺文件或配置无法解析。仍需独立确认实际挂载、数据库只读权限、备份恢复和附件全量回读。若已轮换 RustFS 用户，请核对初始化配置与现用账号的差异，不要重新执行初始化。

先确认 `gameeval-backend:latest` 已构建为本次发布版本，且 `STORE_DIR` 中有本部署生成的 `reader.env`、`writer.env`。若使用其他镜像标签，设置 `MIGRATION_IMAGE` 与后端一致。以下命令保持同一 Shell 中的导出变量，均从共同父目录开始。

```bash
(
  cd GameEvalSys-Backend/deploy/docker-single
  ./migrate.sh all
)
```

- `all` 强制全量，依次执行 `inventory`（验本地原件及原生对象元数据）、`copy`（创建并回读）、`verify`（不挂旧目录，逐一从桶读取全部新旧附件）。任一阶段失败立即停止。可单独执行各阶段。只有 `copy` 同时使用写入账号。脚本不启动业务、Flyway 或依赖服务，不更改数据库，也不删除文件。
- 历史对象键为 `objects/v1/legacy/<小写 SHA-256>`。保留原路径、版本摘要和评分。仅在对象不存在时写入，已有对象也要验证大小及 SHA-256。相同内容共用对象。若存储端不支持条件创建，先在独立桶验收，不能用无条件覆盖代替。
- 核对每一阶段的 `rows` 与停写时记录数一致，`legacy + native` 等于项目及答辩附件总数，且 `failed=0`。退出码 1 为附件失败，按输出的记录 ID、附件类型与阶段查元数据、原件或权限。原名缺失或空白会阻止切换，仅答辩材料四个字段全为 NULL 可省略，修复后重跑。2 为配置或数据库错误，3 为空范围，须核对是否选错数据库。禁止忽略错误后切换。单阶段可设 `MIGRATION_AFTER_ID`（不含）和 `MIGRATION_THROUGH_ID`（含）定位问题，不能用局部成功代替全量验收。
- 全部通过后，在仍然停写时对桶做一次可恢复备份。自托管可停止 RustFS 后对 `gameeval-storage_objects` 做完整冷快照，再启动 RustFS 并重跑 `./migrate.sh verify`。确认只读账号仍可访问。数据库备份不包含对象。

**成功以后单独执行**。两个 `compose.objects-only.yml` 移除原文件挂载，保留后端配置与 BFF 临时卷。以后每次重建都要带上同样的参数，使用 Docker Compose 2.24.4+。

```bash
(
  cd GameEvalSys-Backend/deploy/docker-single
  docker compose --env-file .env --env-file "$STORE_DIR/reader.env" \
    -f docker-compose.yml -f compose.rustfs.yml -f compose.objects-only.yml \
    up -d --no-deps backend
  ./migrate.sh verify
)
# 确认后端已就绪，旧附件可读后再启动上传服务。
(
  cd GameEvalSys-Frontend/deploy/manual
  docker compose --env-file .env --env-file "$STORE_DIR/writer.env" \
    -f docker-compose.yml -f compose.rustfs.yml -f compose.objects-only.yml up -d
)
```

通过受控测试账号核对历史项目、答辩附件、评分和新提交，确认跨用户拒绝后恢复流量。停用临时数据库账号，保留加密备份与原卷至回退窗口结束。若仍有旧上传会话返回本地回执，提醒学生发起新上传。

**回退历史读取**时暂停提交，恢复 `UPLOAD_DIR` 指向已校验的完整副本，从后端重建命令移除 `-f compose.objects-only.yml`，确保 `SUBMISSION_LEGACY_STORAGE=local`。保留 `reader.env` 与私有桶，新对象仍从桶读取。BFF 可以继续写桶。若还要回退写入，必须先恢复双方共用的本地原件目录和 Java 双读，详见下节。不能将数据库单独回滚至切换前。

## 验收与回退

- 本地验收在 Linux 上使用 Docker Compose 2.24.4+、Node、OpenSSL、支持 AWS SigV4 的 curl 和已完成 `npm ci` 的 upload-bff。后端仓库运行 `./deploy/rustfs/smoke.sh`。可设置 `UPLOAD_BFF_DIR` 为绝对路径。脚本使用随机 Compose 项目名、回环随机端口、独立数据库和临时凭据，退出后清理该测试栈。验证直传、分片、重复合并、权限隔离、实际回执、覆盖提交、下载和 AI 文本提取，不调用外部模型。
- 完整演练从后端仓库运行 `./deploy/rustfs/smoke.sh --release ../report/template/2023级1组专业综合实训template.zip`。使用原始 ZIP 和生成的 PDF 走真实 HTTP 登录、分片、直传、越权拒绝、打回重交、教师暂存与确认、学生查分和材料提取。再演练测试库与附件恢复、错误内容阻断、条件写入、将 RustFS 冷备份恢复到新卷、断开原目录、回读及历史读取回退。没有调用外部模型或访问正式站。
- 切换时核对新旧作业和答辩文件的下载哈希，检查授权、拒绝跨用户访问及 AI 解析。BFF 的 `/readyz` 只检查本地目录和签名配置，需用合成作业验证端到端连通性。监控 PUT 失败、附件 404、AI 材料错误、临时磁盘与桶增长。
- 回退写入前确认原本地共享挂载确实可用。仅让 BFF 回到 `local`，Java 保留 `s3` 双读与原桶访问权限。没有共享目录时暂停新上传并恢复存储服务。已有对象引用、在途回执或可续签会话时，不能直接降级到仅支持本地的 Java 版本。
- 按同一恢复点备份 MariaDB、私有桶、历史上传目录和必要会话。凭据与 IAM 配置单独加密保管。先恢复桶与旧目录，再恢复对应数据库，逐项比对路径、大小和哈希后开放下载。禁止用删除卷的命令升级持久部署。

## 后续数据治理

如要求历史追溯，应先为每次正式提交追加不可变版本，再按当前提交、历史版本、评分依赖和可续签会话清点对象。先出差异报告，确定学校保留期、冻结条件和恢复窗口后再设计隔离与清理。仅依据签名有效期无法判断对象是否废弃。
