# Docker 部署

部署主机需要 Docker Engine 或 Docker Desktop（Linux 容器模式），以及支持 `up --wait` 的 Compose v2。预构建镜像当前面向 Linux amd64。使用发布包时进入解压后的 `docker/` 目录，并保留模板里的版本镜像地址。私有 GHCR 包需要先用有读取权限的账号执行 `docker login ghcr.io`。

## 首次配置

Linux / macOS 用 `cp .env.example .env`。Windows PowerShell 用 `Copy-Item .env.example .env`。填写应用数据库密码；内置 MySQL 还需要独立的 root 密码。可用单引号包住含有 `$` 或 `#` 的密码以按原样读取。

新环境用 `openssl rand -base64 32` 生成 `GOVERNANCE_CREDENTIAL_KEY`。PowerShell 可运行：

```powershell
$bytes = New-Object byte[] 32
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
[Convert]::ToBase64String($bytes)
```

保存密钥并限制 `.env` 的访问。已有环境使用原密钥。默认只绑定本机 `127.0.0.1:8080`；其他机器访问时按现场网络配置 HTTPS 反向代理，或在受控内网调整 `WEB_BIND` 和 `WEB_PORT`。

## 内置 MySQL

```sh
docker compose -f compose.yaml -f compose.standalone.yaml up -d --wait
```

MySQL 首次初始化时创建 `governance` 库和应用账号，应用随后通过 Flyway 迁移表结构。数据库端口仅供容器网络使用。初始化后的数据库账号密码需在 MySQL 中修改，并同步调整 `.env`。

内置数据库默认使用 MySQL 8.0 系列镜像，通过 `MYSQL_IMAGE` 指定现场已验证的具体补丁版本。执行应用升级时可保持该值，数据库版本变更按独立维护窗口验证。

## 使用已有 MySQL

填写 `GOVERNANCE_DB_URL`、`GOVERNANCE_DB_USER` 和 `GOVERNANCE_DB_PASSWORD`。地址必须从容器可达，容器内的 `localhost` 指向容器自身。挂载目录 `config/` 可放置额外的 `application.properties`，数据库和凭据密钥请统一通过 `.env` 提供。上线前停止旧应用实例并备份元库。

已有上传驱动时，在首次启动前把原驱动目录复制到卷里的 `/app/data/drivers`。以下命令适用于新建的目标卷，`./legacy-drivers` 为放在当前目录下的旧驱动目录副本：

```sh
docker compose run --rm --no-deps --user 0 --volume ./legacy-drivers:/legacy:ro --entrypoint sh app -c 'cp -R /legacy/. /app/data/drivers/ && chown -R 10001:10001 /app/data/drivers'
docker compose up -d --wait
```

没有旧驱动要迁移时，直接执行第二条命令。

## 从源码构建

进入源码仓库的 `docker/` 目录，按首次配置填写 `.env`，使用 `data-governance:local` 作为镜像名。

```sh
docker compose -f compose.yaml -f compose.standalone.yaml -f compose.build.yaml up -d --build --wait
```

源码构建会在容器中安装前端依赖并打包 Spring Boot JAR，部署主机只需准备 Docker。

## 查看状态、升级和恢复

保持和启动时相同的 Compose 文件组合执行 `ps`、`logs -f app` 或 `down`。打开 Web 首页和 `/api/health` 验证启动。健康接口检查元库连通性。访问全新环境后，用初始化管理员登录并修改密码，随后验证业务数据源、调度和数据服务。

升级前备份元数据库及 Flyway 历史、驱动卷、配置和原凭据密钥。更新 `.env` 中的镜像标签并用同一套 Compose 配置拉取、启动。Flyway 会在启动时迁移数据库。出现不向后兼容的迁移时，恢复升级前数据库备份后再配合旧镜像回退。日常停机使用 `down`，`down -v` 会删除 Compose 管理的数据库与驱动卷。
