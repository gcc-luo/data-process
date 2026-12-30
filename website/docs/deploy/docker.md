---
order: 2
title: Docker Compose 部署
---

# Docker Compose 部署

## 前置条件

- 已安装 Docker 及 Compose v2。
- 准备一个 32 字节随机密钥的 Base64 编码，用于加密数据源与模型凭据（需在多次重启间保持一致）。

## 使用预构建包启动

1. 从 GitHub Releases 下载附有 `data-governance-docker-<版本>.zip` 的版本并解压进入 `docker/` 目录。
2. 复制 `.env.example` 为 `.env`，填写数据库密码与 `GOVERNANCE_CREDENTIAL_KEY`：

```sh
cp .env.example .env
# Windows PowerShell：
# Copy-Item .env.example .env
```

3. 启动应用与内置 MySQL：

```sh
docker compose -f compose.yaml -f compose.standalone.yaml up -d --wait
```

启动完成后访问 `http://127.0.0.1:8080`，首次登录使用 `admin / admin` 并按提示修改密码。

## 连接已有 MySQL

在 `.env` 中填写容器可达的外部 MySQL JDBC 地址、用户名和密码后执行：

```sh
docker compose up -d --wait
```

## 从源码构建并启动

尚无预构建包或需要验证定制代码时，在仓库的 `docker/` 目录填写 `.env` 后运行：

```sh
docker compose -f compose.yaml -f compose.standalone.yaml -f compose.build.yaml up -d --build --wait
```

::: warning 数据备份
两次重启之间务必保留**元数据库**、**驱动目录（`GOVERNANCE_DRIVER_DIR`）**以及**凭据密钥（`GOVERNANCE_CREDENTIAL_KEY`）**，否则已加密的数据源和模型凭据将无法解密。
:::
