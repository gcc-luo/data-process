<p align="center">
  <img src="frontend/public/favicon.svg" alt="数据治理平台图标" width="112" height="112">
</p>

<h1 align="center">数据治理平台 · Data Governance Platform</h1>

<p align="center">
  <strong>真正 100% 开源、无功能限制的企业级数据治理与集成平台</strong><br>
  数据资产、DAG 数据处理、数据服务 API、BI 仪表板与数据大屏、智能问数，以及全局 AI 助手，一套系统全部打通
</p>

<p align="center">
  <a href="https://github.com/gcc-luo/data-process/stargazers"><img src="https://img.shields.io/github/stars/gcc-luo/data-process?style=flat&amp;logo=github" alt="GitHub stars"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache--2.0-blue" alt="license Apache-2.0"></a>
  <img src="https://img.shields.io/badge/版本-v0.1.0--SNAPSHOT-blue" alt="版本 v0.1.0-SNAPSHOT">
  <img src="https://img.shields.io/badge/阶段-开发版-yellow" alt="开发版">
  <img src="https://img.shields.io/badge/Java-17-orange" alt="Java 17">
  <img src="https://img.shields.io/badge/Spring%20Boot-3.5.8-6DB33F?logo=springboot&amp;logoColor=white" alt="Spring Boot 3.5.8">
  <img src="https://img.shields.io/badge/Apache%20Camel-4.18.5-E97826" alt="Apache Camel 4.18.5">
  <img src="https://img.shields.io/badge/Vue-3.5-42B883?logo=vuedotjs&amp;logoColor=white" alt="Vue 3.5">
  <a href="docker/README.md"><img src="https://img.shields.io/badge/Docker-Compose-2496ED?logo=docker&amp;logoColor=white" alt="Docker Compose"></a>
</p>

<p align="center">
  <strong><a href="https://gcc-luo.github.io/data-process/">在线用户手册</a> · <a href="#为什么选择本项目">为什么选择</a> · <a href="#快速开始">快速开始</a> · <a href="#系统截图">系统截图</a> · <a href="docker/README.md">Docker 部署</a> · <a href="docs/delivery/00-文档总目录.md">交付文档</a> · <a href="#english">English</a></strong>
</p>

<p align="center">
  <a href="#系统截图"><img src="docs/images/00-home.png" alt="数据治理平台首页工作台" width="100%"></a>
</p>

> 当前为 v0.1.0 开发版本，请勿用于生产。数据库与业务功能验证范围见[数据库验证记录](docs/verification/database-matrix.md)。

## 项目简介

面向企业内部的数据治理和集成场景。从登记业务数据源、发现物理表开始，可编排数据处理任务并将结果用于数据 API、仪表板、大屏或智能问数。平台元数据存放在 MySQL，业务读写在配置的源库和目标库进行，数据源与模型凭据加密保存。

- **全链路数据治理**：统一覆盖数据资产、DAG 任务编排、数据服务 API 网关、BI 数据集/仪表板/大屏、智能问数与细粒度 RBAC 权限，一套系统打通数据接入到消费
- **菜单搜索**：顶栏搜索入口或 `Ctrl + K` / `⌘ + K` 快速检索可访问页面，支持按页面名称、所属模块与分组多关键字匹配、命中高亮、默认展示全部可访问菜单与键盘上下选择回车跳转
- **全局 AI 助手**：顶栏按钮 / 右下角悬浮按钮 / `Ctrl + I` 随时唤起，支持抽屉与分屏模式、会话管理与 Excel/CSV 附件，自动调用平台工具查询、诊断与操作，删除 / 发布等高风险动作先确认再执行（[使用手册](https://gcc-luo.github.io/data-process/manual/agent/)）
- **真正 100% 开源**：全部 6 大模块与全局 AI 助手、全部前后端源码与交付文档完整开放，**没有商业版、没有隐藏模块、没有授权码、不限制用户数与数据量**，基于 Apache-2.0 协议，个人与企业均可免费商用
- **AI + BI 原生融合**：支持单源/联邦 BI 数据集、18 类图表、多页面大屏公开分享，以及基于混合 RAG 知识库的 SSE 流式自然语言问数（NL2SQL）
- **私有化自主可控**：部署在企业自有服务器或内网，业务数据保留在配置的源库与目标库中，数据源与模型凭据加密存储，不绑定任何云厂商
- **现代技术栈、易于二开**：Spring Boot 3.5 + Apache Camel 4.18 + Vue 3.5 + Element Plus + Vue Flow + ECharts 6，Docker Compose 一条命令启动，配套完整在线手册与交付设计文档

> 如果这个项目对你有帮助，欢迎点一下右上角的 **Star**，这是对持续开源迭代最大的鼓励！

## 为什么选择本项目

### 与常见方案对比

<table>
  <thead>
    <tr>
      <th width=104 align=left>对比项</th>
      <th width=210 align=left>商业数据中台 / BI</th>
      <th width=210 align=left>开源 + 商业版平台</th>
      <th align=left>本项目（数据治理平台）</th>
    </tr>
  </thead>
  <tbody>
    <tr>
      <td><b>费用</b></td>
      <td>按用户数、模块或年费收费，实施费另计</td>
      <td>开源版免费，核心高级功能常需购买商业版</td>
      <td><b>完全免费</b>，没有付费版本</td>
    </tr>
    <tr>
      <td><b>功能范围</b></td>
      <td>按购买模块开通</td>
      <td>开源版多为单一工具（仅同步或仅看板）</td>
      <td><b>全部 6 大模块 + AI 助手开源</b>：资产、数据处理、数据服务、BI 分析、智能问数、系统管理、AI 助手</td>
    </tr>
    <tr>
      <td><b>源码开放</b></td>
      <td>不提供</td>
      <td>只开放部分源码</td>
      <td><b>全部源码开放</b>，可审计、可自由修改</td>
    </tr>
    <tr>
      <td><b>数据归属</b></td>
      <td>SaaS 版数据在厂商服务器</td>
      <td>私有化部署</td>
      <td><b>私有化部署</b>，数据完全留在自有服务器与内网</td>
    </tr>
    <tr>
      <td><b>授权限制</b></td>
      <td>按授权人数、数据源或调用量限制</td>
      <td>部分功能或并发受限</td>
      <td><b>没有授权码</b>，系统本身不限制用户数与数据量</td>
    </tr>
    <tr>
      <td><b>二次开发</b></td>
      <td>依赖厂商或认证伙伴</td>
      <td>闭源部分无法改动</td>
      <td><b>完全自主</b>，配套在线用户手册与完整交付设计文档</td>
    </tr>
  </tbody>
</table>

### 适合谁使用

<table>
  <thead>
    <tr>
      <th width=190 align=left>适用人群</th>
      <th align=left>能得到什么</th>
    </tr>
  </thead>
  <tbody>
    <tr>
      <td><b>中小企业团队</b></td>
      <td>零软件授权费用，一套平台打通数据源纳管、加工同步、API 服务、看板大屏与智能问数</td>
    </tr>
    <tr>
      <td><b>软件服务商 / 交付团队</b></td>
      <td>免授权费的开源底座，可按客户需求二次开发与私有化交付，不受商业授权约束</td>
    </tr>
    <tr>
      <td><b>数据开发 / BI 分析师</b></td>
      <td>可视化 DAG 编排、受控数据服务网关、联邦 BI 数据集与多页面大屏，快速响应业务需求</td>
    </tr>
    <tr>
      <td><b>Java / Vue 开发者</b></td>
      <td>完整的企业级实践项目：Spring Boot 3.5 + Apache Camel 4.18 + Vue 3.5 + RBAC + RAG 问数 + Docker 部署</td>
    </tr>
  </tbody>
</table>

## 功能模块

<table>
  <thead>
    <tr>
      <th width=104 align=left>模块</th>
      <th align=left>主要能力</th>
    </tr>
  </thead>
  <tbody>
    <tr>
      <td><b>系统管理</b></td>
      <td>部门、用户、角色、菜单、登录安全、在线会话和审计</td>
    </tr>
    <tr>
      <td><b>数据资产</b></td>
      <td>数据源与 JDBC 驱动管理、数据字典、数据对象和主数据</td>
    </tr>
    <tr>
      <td><b>数据处理</b></td>
      <td>DAG 任务编排与工作流、SQL 加工、字段映射、定时调度、重试、补跑和数据库增量轮询</td>
    </tr>
    <tr>
      <td><b>数据服务</b></td>
      <td>发布单对象或同源只读 SQL API，支持草稿调试、服务空间、密钥轮换、限流与调用统计</td>
    </tr>
    <tr>
      <td><b>BI 分析</b></td>
      <td>BI 数据集、仪表板、数据大屏和公开分享</td>
    </tr>
    <tr>
      <td><b>智能问数</b></td>
      <td>对话、知识配置、模型管理和问答日志，模型服务由部署环境配置</td>
    </tr>
    <tr>
      <td><b>AI 助手</b></td>
      <td>全局对话式智能体：感知页面上下文，自动调用数据资产、BI 与系统管理工具完成查询、诊断与操作；工具轨迹全程可见，删除 / 发布等高风险操作需人工确认</td>
    </tr>
  </tbody>
</table>

## 业务架构

![数据治理平台业务架构图](docs/images/arch/business.png)

## 系统截图

以下截图取自本地开发环境，严格按照平台一级菜单与二级菜单结构展示各模块界面。

### 登录与首页

<table>
    <tr>
        <td width="50%"><img src="docs/images/01-login.png" alt="登录页" width="100%"/><p align="center">登录页</p></td>
        <td width="50%"><img src="docs/images/00-home.png" alt="首页" width="100%"/><p align="center">首页</p></td>
    </tr>
</table>

### 数据资产

<table>
    <tr>
        <td width="50%"><img src="docs/images/02-datasources.png" alt="数据资产 / 数据源" width="100%"/><p align="center">数据源</p></td>
        <td width="50%"><img src="docs/images/04-drivers.png" alt="数据资产 / 驱动管理" width="100%"/><p align="center">驱动管理</p></td>
    </tr>
    <tr>
        <td width="50%"><img src="docs/images/11-dictionary.png" alt="数据资产 / 数据字典" width="100%"/><p align="center">数据字典</p></td>
        <td width="50%"><img src="docs/images/12-data-objects.png" alt="数据资产 / 数据对象" width="100%"/><p align="center">数据对象</p></td>
    </tr>
    <tr>
        <td width="50%"><img src="docs/images/13-master-data.png" alt="数据资产 / 主数据" width="100%"/><p align="center">主数据</p></td>
        <td width="50%"></td>
    </tr>
</table>

### 数据处理

<table>
    <tr>
        <td width="50%"><img src="docs/images/14-processing-tasks.png" alt="数据处理 / 处理任务" width="100%"/><p align="center">处理任务</p></td>
        <td width="50%"><img src="docs/images/19-task-studio.png" alt="数据处理 / 处理任务 · 任务编排画布" width="100%"/><p align="center">处理任务 · 任务编排画布</p></td>
    </tr>
</table>

### 数据服务

<table>
    <tr>
        <td width="50%"><img src="docs/images/16-services.png" alt="数据服务 / 服务管理" width="100%"/><p align="center">服务管理</p></td>
        <td width="50%"><img src="docs/images/21-service-spaces.png" alt="数据服务 / 服务空间" width="100%"/><p align="center">服务空间</p></td>
    </tr>
</table>

### 数据大屏

<table>
    <tr>
        <td width="50%"><img src="docs/images/20-bi-dashboard.png" alt="数据大屏 / 仪表板" width="100%"/><p align="center">仪表板</p></td>
        <td width="50%"><img src="docs/images/17-bi-screens.png" alt="数据大屏 / 数据大屏" width="100%"/><p align="center">数据大屏</p></td>
    </tr>
    <tr>
        <td width="50%"><img src="docs/images/22-bi-datasets.png" alt="数据大屏 / 数据集" width="100%"/><p align="center">数据集</p></td>
        <td width="50%"></td>
    </tr>
</table>

### 智能问数

<table>
    <tr>
        <td width="50%"><img src="docs/images/18-askdata.png" alt="智能问数 / 智能问数" width="100%"/><p align="center">智能问数</p></td>
        <td width="50%"><img src="docs/images/23-askdata-knowledge.png" alt="智能问数 / 知识库" width="100%"/><p align="center">知识库</p></td>
    </tr>
    <tr>
        <td width="50%"><img src="docs/images/24-askdata-models.png" alt="智能问数 / 模型管理" width="100%"/><p align="center">模型管理</p></td>
        <td width="50%"><img src="docs/images/25-askdata-logs.png" alt="智能问数 / 问答日志" width="100%"/><p align="center">问答日志</p></td>
    </tr>
</table>

### AI 助手

<table>
    <tr>
        <td width="50%"><img src="docs/images/26-ai-assistant.png" alt="AI 助手 / 对话与工具轨迹" width="100%"/><p align="center">AI 助手 · 对话与工具轨迹</p></td>
        <td width="50%"><img src="docs/images/27-ai-assistant-confirm.png" alt="AI 助手 / 高风险操作确认" width="100%"/><p align="center">AI 助手 · 高风险操作确认</p></td>
    </tr>
</table>

### 系统管理

<table>
    <tr>
        <td width="50%"><img src="docs/images/05-departments.png" alt="系统管理 / 部门管理" width="100%"/><p align="center">部门管理</p></td>
        <td width="50%"><img src="docs/images/06-roles.png" alt="系统管理 / 角色管理" width="100%"/><p align="center">角色管理</p></td>
    </tr>
    <tr>
        <td width="50%"><img src="docs/images/07-users.png" alt="系统管理 / 用户管理" width="100%"/><p align="center">用户管理</p></td>
        <td width="50%"><img src="docs/images/08-menus.png" alt="系统管理 / 菜单管理" width="100%"/><p align="center">菜单管理</p></td>
    </tr>
    <tr>
        <td width="50%"><img src="docs/images/09-audit.png" alt="系统管理 / 审计记录" width="100%"/><p align="center">审计记录</p></td>
        <td width="50%"><img src="docs/images/10-permissions.png" alt="系统管理 / 权限管理" width="100%"/><p align="center">权限管理</p></td>
    </tr>
</table>

## 系统架构

![数据治理平台技术架构图](docs/images/arch/tech.png)

浏览器通过同一端口访问 Vue 页面和 API。Spring Boot 管理权限、调度和业务接口，通过 Apache Camel 访问配置的业务数据库或 HTTP 服务，通过 Flyway 维护 MySQL 元数据库。部署应用为单实例，两次启动之间保留元数据库、驱动和凭据密钥。

## 快速开始

### 方式一 · Docker Compose（推荐）

安装 Docker 和 Compose v2。从 [Releases](https://github.com/gcc-luo/data-process/releases) 下载附有 `data-governance-docker-<版本>.zip` 的版本，解压并进入 `docker/`。复制 `.env.example` 为 `.env`，填写数据库密码和凭据密钥，启动应用及内置 MySQL：

```sh
cp .env.example .env
# 编辑 .env 后启动
docker compose -f compose.yaml -f compose.standalone.yaml up -d --wait
```

Windows PowerShell 中使用 `Copy-Item .env.example .env`。默认访问 `http://127.0.0.1:8080`，首次登录使用 `admin / admin` 并按提示修改密码。使用已有 MySQL 时填写容器可达的 JDBC 地址并运行 `docker compose up -d --wait`。

尚无预构建包或需要验证定制代码时，在源码的 `docker/` 中填写同样的配置，使用下述命令构建并启动：

```sh
docker compose -f compose.yaml -f compose.standalone.yaml -f compose.build.yaml up -d --build --wait
```

密钥生成、已有环境切换、驱动迁移和备份恢复见 [Docker 部署手册](docker/README.md)。

### 方式二 · 源码运行

准备 Java 17、Maven、Node.js 20.19+ 或 22.12+、npm 和 MySQL 8。先创建 `governance` 数据库并授权应用账号，在当前终端配置下列变量，然后启动后端。以下为 Bash 示例，PowerShell 使用 `$env:变量名 = "值"`。

```sh
export GOVERNANCE_DB_URL=jdbc:mysql://localhost:3306/governance
export GOVERNANCE_DB_USER=your_database_user
export GOVERNANCE_DB_PASSWORD=your_database_password
export GOVERNANCE_CREDENTIAL_KEY=your_base64_encoded_32_byte_key
mvn -f backend/pom.xml spring-boot:run
```

后端启动时执行 Flyway 迁移。另开终端启动前端，访问 `http://localhost:5173`。Vite 将 `/api` 代理到后端 8080 端口。

```sh
cd frontend
npm ci
npm run dev
```

### 方式三 · Java 单机部署

在构建机执行 `bash scripts/build-release.sh`，或在 Windows 执行 `powershell -File scripts/build-release.ps1`。解压 `release/` 下的发布包，在目标机准备 Java 17 和 MySQL 8，填写包内的 `config/application.properties`，运行对应平台的启动脚本。详见 [部署运维说明书](docs/delivery/08-部署运维说明书.md)。

### 验证命令

```sh
mvn -f backend/pom.xml test
node --test frontend/tests/*.test.js
npm --prefix frontend run build
```

## 技术栈

<table>
  <thead>
    <tr>
      <th width=124 align=left>分类</th>
      <th width=220 align=left>技术</th>
      <th align=left>说明</th>
    </tr>
  </thead>
  <tbody>
    <tr>
      <td><b>前端框架</b></td>
      <td>Vue 3.5 / Element Plus 2.14</td>
      <td>统一前端界面</td>
    </tr>
    <tr>
      <td><b>画布与图表</b></td>
      <td>Vue Flow 1.48 / ECharts 6</td>
      <td>工作流编排、报表看板</td>
    </tr>
    <tr>
      <td><b>代码编辑</b></td>
      <td>Monaco Editor 0.52</td>
      <td>SQL 脚本编辑（懒加载）</td>
    </tr>
    <tr>
      <td><b>前端构建</b></td>
      <td>Vite 7</td>
      <td>开发服务器将 <code>/api</code> 代理至后端 8080 端口</td>
    </tr>
    <tr>
      <td><b>后端框架</b></td>
      <td>Spring Boot 3.5.8（Java 17）</td>
      <td>模块化单体后端</td>
    </tr>
    <tr>
      <td><b>集成路由</b></td>
      <td>Apache Camel 4.18</td>
      <td>数据库读写、字段映射、SQL 加工</td>
    </tr>
    <tr>
      <td><b>安全</b></td>
      <td>Spring Security</td>
      <td>会话认证、权限控制、凭据加密</td>
    </tr>
    <tr>
      <td><b>元数据迁移</b></td>
      <td>Flyway</td>
      <td>启动时自动执行 MySQL 专用脚本并记录版本</td>
    </tr>
    <tr>
      <td><b>元数据库</b></td>
      <td>MySQL 8.0</td>
      <td>8.0.33 已通过基础迁移验证</td>
    </tr>
    <tr>
      <td><b>业务源/目标库</b></td>
      <td>MySQL 5.x / 8.x、PostgreSQL、Oracle 11g / 12c+、SQL Server</td>
      <td>按“类型+大版本”档案连接，完整兼容性仍待验证</td>
    </tr>
  </tbody>
</table>

## 配置说明

<table>
  <thead>
    <tr>
      <th width=280 align=left>环境变量</th>
      <th width=110 align=left>默认值</th>
      <th align=left>说明</th>
    </tr>
  </thead>
  <tbody>
    <tr>
      <td><code>GOVERNANCE_DB_URL</code></td>
      <td>无（必填）</td>
      <td>元数据库 JDBC 连接地址</td>
    </tr>
    <tr>
      <td><code>GOVERNANCE_DB_USER</code></td>
      <td>无（必填）</td>
      <td>元数据库用户名</td>
    </tr>
    <tr>
      <td><code>GOVERNANCE_DB_PASSWORD</code></td>
      <td>无（必填）</td>
      <td>元数据库密码</td>
    </tr>
    <tr>
      <td><code>GOVERNANCE_CREDENTIAL_KEY</code></td>
      <td>无（必填）</td>
      <td>32 字节随机密钥的 Base64 编码，用于加密数据源凭据，需跨重启保持一致</td>
    </tr>
    <tr>
      <td><code>GOVERNANCE_DRIVER_DIR</code></td>
      <td><code>./drivers</code></td>
      <td>业务数据源驱动目录，内置驱动启动时自动释放注册，上传驱动持久保存，需随部署一起备份</td>
    </tr>
    <tr>
      <td><code>GOVERNANCE_SESSION_TIMEOUT</code></td>
      <td><code>30m</code></td>
      <td>用户会话超时时间</td>
    </tr>
    <tr>
      <td><code>GOVERNANCE_QUERY_MAX_CONCURRENCY</code></td>
      <td><code>8</code></td>
      <td>受控查询、报表及数据服务共用的并发上限，超出时请求立即失败</td>
    </tr>
    <tr>
      <td><code>GOVERNANCE_QUERY_TIMEOUT_SECONDS</code></td>
      <td><code>30</code></td>
      <td>查询超时（秒），由 JDBC 驱动执行，实际取消效果依赖数据库和驱动</td>
    </tr>
    <tr>
      <td><code>GOVERNANCE_QUERY_MAX_ROWS</code></td>
      <td><code>1000</code></td>
      <td>单次查询返回行数上限</td>
    </tr>
    <tr>
      <td><code>GOVERNANCE_EXECUTION_MAX_CONCURRENT</code></td>
      <td><code>8</code></td>
      <td>批处理任务及工作流节点共用的执行并发上限（1–64），不包含持续增量同步；等待执行配额的实例当前可能显示为运行中</td>
    </tr>
  </tbody>
</table>

## 项目结构

```
data-process
├── backend                         -- 后端（Spring Boot + Apache Camel）
│   ├── drivers                     -- 业务数据源驱动目录（运行时）
│   └── src/main
│       ├── java/com/example/governance
│       │   ├── organization        -- 部门、用户、角色、菜单、审计、在线用户
│       │   ├── security            -- 会话认证、验证码、凭据加密
│       │   ├── assets              -- 数据源、数据集、驱动管理
│       │   ├── query               -- 数据预览与聚合分析
│       │   ├── workflow            -- 任务、工作流、调度与执行
│       │   ├── realtime            -- 持续增量同步
│       │   ├── serviceapi          -- 数据服务发布与外部调用
│       │   ├── report              -- 报表与看板
│       │   └── bootstrap           -- 首次管理员初始化
│       └── resources/db/mysql      -- MySQL 专用 Flyway 迁移脚本
├── frontend                        -- 前端（Vue 3 + Element Plus）
│   ├── src                         -- 页面与组件（数据源、查询、任务、画布、报表等）
│   └── tests                       -- 前端单元测试
├── docker                          -- Dockerfile、Compose 配置与部署手册
├── scripts                         -- Java 单机打包与启动模板
└── docs                            -- 设计规格、实施计划与验证记录
```

## 已知限制与注意事项

- **未完成能力**：任务编排中 Kafka、Python Worker、存储过程、Flink、MinIO/S3、FTP、异常处理/DLQ、JOIN/WAIT_ALL 汇聚均标“即将支持”并禁用；节点间大数据对象存储交接、SSE 实时推送、数据预览持久化尚未实现。详见 [架构决策](docs/workflow/ARCHITECTURE_DECISIONS.md) 与 [资产差距](docs/workflow/EXISTING_ASSETS.md)。
- **重放风险**：数据库处理和工作流的重试与补跑可能重放数据，使用前必须自行确认写入幂等性和业务日期条件；追加重试可能产生重复。
- **增量同步边界**：轮询同步不能捕获删除和迟到数据，不等同于 CDC。
- **权限快照**：数据权限在查询开始时按一致性快照解析。授权撤销后新查询会使用新规则；已经开始的查询可能继续完成。
- **元数据库迁移**：平台元数据库使用 MySQL 专用 Flyway 脚本（`backend/src/main/resources/db/mysql/`），启动时自动升级并记录版本。原 PostgreSQL 脚本保留在 `db/migration/`，供既有 H2 测试使用；切换已有 PostgreSQL 部署时，不要直接复用其 Flyway 历史表或假设数据会自动转移，需要先备份并单独制定和验证数据迁移方案。
- **V43/V44 数据服务升级说明**：V43 迁移会按外键顺序删除旧版数据服务四表（`service_invocations`、`service_grants`、`service_callers`、`data_services`）并重建对象数据服务与企业服务空间表结构；V44 移除独立 `service_source_credentials` 表，直接复用数据源管理连接（无关数据集与数据对象保留不受影响）。MySQL DDL 无法跨表原子回滚，必须在单实例停写维护窗口前完成元库备份并验证备份可恢复，失败时按备份回滚而非直接执行 Flyway `repair`。
- **数据服务 SQL 模式默认拒绝（fail-closed）**：`SqlDialectSupport` 默认将四类数据源方言标记为 `UNVERIFIED`；在真实数据库完成只读账号权限拒写及方言 SQL 核验并通过 `governance.data-service.verified-sql-dialects` 显式放行前，仅可使用单对象模式发布与调用。
- **部署安全**：部署环境应通过 HTTPS 保护用户会话和数据服务令牌，并限制环境变量及数据库凭据的访问。

## 相关文档

- [交付文档总目录](docs/delivery/00-文档总目录.md)
- [平台设计规格](docs/superpowers/specs/2026-11-15-data-governance-platform-design.md)
- [子系统计划](docs/superpowers/plans/2026-11-15-subsystems.md)
- [功能进度清单](docs/superpowers/plans/progress-checklist.md)
- [数据库验证记录](docs/verification/database-matrix.md)

## English

**Data Governance Platform** is a truly 100% open-source, full-featured data governance and integration platform with no paid edition and no feature restrictions, built with **Spring Boot 3.5 + Apache Camel 4.18 + Vue 3.5 + Element Plus**. It unifies data asset management (datasources, JDBC drivers, dictionaries, data objects, master data), DAG task orchestration, governed data service APIs, BI datasets / dashboards / data screens, hybrid-RAG natural-language analytics (AskData), and fine-grained RBAC system administration.

- Every module and every line of source code is open: no paid edition, no hidden modules, no license keys; **Apache-2.0 licensed, free for commercial use**
- Self-hosted with encrypted credentials; business data stays in your own databases and infrastructure
- One-command Docker Compose deployment, complete online user manual, and full delivery design docs

Online Manual: https://gcc-luo.github.io/data-process/

## 开源协议

本项目基于 [Apache License 2.0](LICENSE) 开源协议发布。在遵守该协议条款的前提下，你可以自由使用、修改、分发本项目源代码，也可免费用于商业用途。

---

<p align="center">Apache License 2.0 © 2026 数据治理平台</p>
