---
order: 3
title: 源码与单机部署
---

# 源码运行与 Java 单机部署

## 源码运行（开发调试）

### 环境要求

- Java 17
- Maven
- Node.js 20.19+ 或 22.12+ 与 npm
- MySQL 8

### 启动后端

先创建 `governance` 数据库并授权应用账号，然后设置环境变量并启动：

```sh
export GOVERNANCE_DB_URL=jdbc:mysql://localhost:3306/governance
export GOVERNANCE_DB_USER=your_database_user
export GOVERNANCE_DB_PASSWORD=your_database_password
export GOVERNANCE_CREDENTIAL_KEY=your_base64_encoded_32_byte_key
mvn -f backend/pom.xml spring-boot:run
```

> Windows PowerShell 中使用 `$env:变量名 = "值"` 设置环境变量。

### 启动前端

另开终端启动 Vite 开发服务器（自动将 `/api` 代理到后端 `8080` 端口）：

```sh
cd frontend
npm ci
npm run dev
```

访问 `http://localhost:5173`。

## Java 单机部署

1. 在构建机执行打包脚本：
   - Linux / macOS：`bash scripts/build-release.sh`
   - Windows：`powershell -File scripts/build-release.ps1`
2. 解压 `release/` 下生成的发布包。
3. 在目标机准备 Java 17 和 MySQL 8，填写包内的 `config/application.properties`。
4. 运行对应平台的启动脚本即可。

## 常用验证命令

```sh
mvn -f backend/pom.xml test
node --test frontend/tests/*.test.js
npm --prefix frontend run build
```
