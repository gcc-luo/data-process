<h1 align="center" style="margin: 30px 0 30px; font-weight: bold;">数据治理平台 v0.1.0</h1>
<h4 align="center">基于 Spring Boot + Apache Camel + Vue 3 的单节点数据治理平台</h4>
<p align="center">
	<img src="https://img.shields.io/badge/阶段-开发版本-yellow.svg" alt="开发版本">
	<img src="https://img.shields.io/badge/版本-v0.1.0-brightgreen.svg" alt="版本">
	<img src="https://img.shields.io/badge/Java-17-orange.svg" alt="Java 17">
	<img src="https://img.shields.io/badge/Spring%20Boot-3.5.8-6db33f.svg" alt="Spring Boot 3.5.8">
	<img src="https://img.shields.io/badge/Vue-3.5-42b883.svg" alt="Vue 3.5">
</p>

> **⚠️ 开发版本，请勿用于生产。** 尚有设计要求未完成，也没有完成真实数据库兼容性及生产环境验证。剩余工作以 [子系统计划](docs/superpowers/plans/2026-11-15-subsystems.md)、[功能进度清单](docs/superpowers/plans/progress-checklist.md) 和 [数据库验证记录](docs/verification/database-matrix.md) 为准。

## 平台简介

数据治理平台是一套面向单个客户企业的单节点数据治理系统，提供统一界面，涵盖组织权限、数据资产、数据处理、数据服务、数据报表和系统管理。首期支持 MySQL、PostgreSQL、Oracle、SQL Server 数据源档案，支持批处理及数据库增量轮询形成的持续同步；Kafka、Flink 留作后续扩展。

* 前端采用 Vue 3、Element Plus，工作流画布基于 Vue Flow，报表图表基于 ECharts。
* 后端采用 Spring Boot 3.5（Java 17）、Spring Security、Apache Camel 4.18 与 Flyway，首期不拆分微服务。
* Apache Camel 作为统一集成与路由层，负责数据库读写、字段映射、过滤和 SQL 加工；SQL 在所选数据库内执行。
* 权限认证使用会话与按需验证码，支持按权限动态加载菜单，数据访问规则可细化到部门和字段。
* 平台元数据保存在 MySQL 元数据库，业务数据保留在配置的业务数据库中；数据源连接凭据加密保存，密钥与数据分开管理。
* 单节点部署不具备节点高可用，进程或主机故障会中断任务；平台元数据和执行记录需持久化并纳入备份恢复。

## 技术栈

| 分类 | 技术 | 说明 |
| :--- | :--- | :--- |
| 前端框架 | Vue 3.5 / Element Plus 2.14 | 统一前端界面 |
| 画布与图表 | Vue Flow 1.48 / ECharts 6 | 工作流编排、报表看板 |
| 代码编辑 | Monaco Editor 0.52 | SQL 脚本编辑（懒加载） |
| 前端构建 | Vite 7 | 开发服务器将 `/api` 代理至后端 8080 端口 |
| 后端框架 | Spring Boot 3.5.8（Java 17） | 模块化单体后端 |
| 集成路由 | Apache Camel 4.18 | 数据库读写、字段映射、SQL 加工 |
| 安全 | Spring Security | 会话认证、权限控制、凭据加密 |
| 元数据迁移 | Flyway | 启动时自动执行 MySQL 专用脚本并记录版本 |
| 元数据库 | MySQL 8.0 | 8.0.33 已通过基础迁移验证 |
| 业务源/目标库 | MySQL 5.x / 8.x、PostgreSQL、Oracle 11g / 12c+、SQL Server | 按“类型+大版本”档案连接，完整兼容性仍待验证 |

## 内置功能

1.  部门管理：配置系统组织机构树，支持部门移动与删除，数据权限按部门划分。
2.  用户管理：用户创建、编辑、启停、密码重置与角色分配，支持用户导入导出。
3.  角色管理：角色维护与功能权限分配，按部门和字段配置数据访问规则。
4.  菜单管理：配置平台导航菜单与图标，按权限动态加载。
5.  数据源管理：数据库连接登记、修改、删除与批量删除，保存前连接测试、表字段发现；按“类型+大版本”档案连接（MySQL 5.x/8.x、PostgreSQL、Oracle 11g/12c+、SQL Server），连接参数仅限档案白名单，Oracle 支持 SID/服务名切换。
6.  驱动管理：内置常用 JDBC 驱动，启动时自动释放注册；管理员可上传驱动 jar，隔离类加载、多版本共存，上传驱动持久保存。
7.  数据集管理：数据集登记、查看、删除及仅新增字段的重新采集，按角色配置行（部门范围）列（字段访问）权限，预览、分析与服务由后端统一执行规则。
8.  数据查询：受权限约束的数据集预览、多条件筛选、分组、聚合和排序。
9.  任务编排（DataCraft 式组件化 DAG）：左侧组件库拖拽来源/处理/目的/控制组件，中央 Vue Flow 画布连线，右侧动态配置面板（基础/高级/重试/日志四页签，Monaco SQL 编辑、命名参数绑定、字段映射表），底部运行控制台（运行日志/节点状态/数据预览）。草稿 revision 乐观锁保存、后端校验定位节点、发布冻结不可变版本、手动运行与运行测试（dry-run）、逐节点状态/重试、增量水位、条件分支/数据清洗/UNION 汇聚、HTTP 来源/推送（SSRF 守卫）、任务级 Cron 定时。组件注册表驱动，未实现组件（Kafka/Python/存储过程/Flink 等）标“即将支持”禁用。详见 [架构决策](docs/workflow/ARCHITECTURE_DECISIONS.md)。
10. 工作流：DAG 画布拖动连线、顺序及有限并行分支、固定任务版本与节点布局；手动、定时触发，执行记录、有限次数的安全重试和按业务日期补跑，进程重启后中断实例可恢复。
11. 实时同步：基于单调递增水位及主键复合游标的数据库轮询同步，支持启停及停止状态下调整间隔和批次。不能捕获删除和迟到数据，不等同于 CDC。
12. 数据服务与服务空间：基于已登记物理数据对象发布数据 API，四步配置向导（基本信息 / 单对象或同源只读 SQL 查询 / 在线草稿调试 / 不可变版本发布确认）、直接复用数据源管理连接并在只读事务模式下查询、企业服务空间（多密钥创建与平滑轮换、服务授权与每分钟限流、调用统计），支持无状态外部调用 `GET/POST /api/data-service/{path}`（Bearer Token 鉴权）及仅针对已发布版本的无 Cookie 外部验证弹窗。
13. 数据报表：个人报表与看板管理，运行时重新校验数据权限。
14. 审计日志：关键操作事件记录与查询，按操作、操作人、结果、时间筛选，支持导出。
15. 在线用户：当前活跃会话监控，支持强制下线。
16. 登录安全：按需图形验证码（单次使用、两分钟过期），首次登录或密码重置后强制修改密码，个人中心。
17. 资源控制：受控查询、报表及数据服务共用并发、超时与行数上限；批处理任务及工作流节点共用执行并发上限。


18. 数据字典：按目录维护字典条目，支持模板下载和导入。
19. 数据对象与主数据：发现并登记物理表，管理对象结构；对主数据记录进行查询、维护、导入导出与历史查询。
20. BI 分析：提供 BI 数据集、看板和大屏相关功能，支持分享；具体能力和验证范围参见 [BI 数据集设计](docs/superpowers/specs/2026-12-03-bi-phase1-datasets-design.md) 与 [看板设计](docs/superpowers/specs/2026-12-03-bi-phase2-dashboard-design.md)。
21. 智能问数：提供对话、知识配置、模型配置及日志页面；接入模型和业务数据前需按实际环境配置并验证。参见 [智能问数设计](docs/superpowers/specs/2026-12-07-askdata-module-design.md)。

## 演示图

以下截图取自本地开发环境，使用演示数据展示各模块的主要界面。

### 登录与数据资产

<table>
    <tr>
        <td><img src="docs/images/01-login.png" alt="登录页"/><p align="center">登录页</p></td>
        <td><img src="docs/images/02-datasources.png" alt="数据源管理"/><p align="center">数据源管理</p></td>
    </tr>
    <tr>
        <td><img src="docs/images/03-datasets.png" alt="数据集管理"/><p align="center">数据集管理</p></td>
        <td><img src="docs/images/04-drivers.png" alt="驱动管理"/><p align="center">驱动管理</p></td>
    </tr>
</table>

### 数据治理

<table>
    <tr>
        <td><img src="docs/images/11-dictionary.png" alt="数据字典"/><p align="center">数据字典</p></td>
        <td><img src="docs/images/12-data-objects.png" alt="数据对象"/><p align="center">数据对象</p></td>
    </tr>
    <tr>
        <td><img src="docs/images/13-master-data.png" alt="主数据"/><p align="center">主数据</p></td>
        <td><img src="docs/images/14-processing-tasks.png" alt="处理任务"/><p align="center">处理任务</p></td>
    </tr>
    <tr>
        <td><img src="docs/images/15-realtime.png" alt="实时同步"/><p align="center">实时同步</p></td>
        <td><img src="docs/images/16-services.png" alt="数据服务"/><p align="center">数据服务</p></td>
    </tr>
    <tr>
        <td colspan="2"><img src="docs/images/19-task-studio.png" alt="任务编排画布"/><p align="center">任务编排画布</p></td>
    </tr>
</table>

### 分析与智能

<table>
    <tr>
        <td><img src="docs/images/17-bi-screens.png" alt="数据大屏"/><p align="center">数据大屏</p></td>
        <td><img src="docs/images/18-askdata.png" alt="智能问数"/><p align="center">智能问数</p></td>
    </tr>
    <tr>
        <td colspan="2"><img src="docs/images/20-bi-dashboard.png" alt="BI 仪表板"/><p align="center">BI 仪表板</p></td>
    </tr>
</table>

### 系统管理

<table>
    <tr>
        <td><img src="docs/images/05-departments.png" alt="部门管理"/><p align="center">部门管理</p></td>
        <td><img src="docs/images/06-roles.png" alt="角色管理"/><p align="center">角色管理</p></td>
    </tr>
    <tr>
        <td><img src="docs/images/07-users.png" alt="用户管理"/><p align="center">用户管理</p></td>
        <td><img src="docs/images/08-menus.png" alt="菜单管理"/><p align="center">菜单管理</p></td>
    </tr>
    <tr>
        <td><img src="docs/images/09-audit.png" alt="审计记录与详情"/><p align="center">审计记录与详情</p></td>
        <td><img src="docs/images/10-permissions.png" alt="权限管理"/><p align="center">权限管理</p></td>
    </tr>
</table>

## 快速开始

### 环境要求

- JDK 17、Maven
- Node.js（20.19+ 或 22.12+，Vite 7 要求）、npm
- MySQL 元数据库（8.0.33 已通过基础迁移验证）

### 一键打包（推荐）

构建机执行一条命令即可生成可分发压缩包（前端页面内置到 jar）：

```sh
# Windows
powershell -ExecutionPolicy Bypass -File scripts\build-release.ps1
# Linux / macOS
bash scripts/build-release.sh
```

产物位于 `release/data-governance-<version>/`，包含 `app.jar`、`config/application.properties`、`drivers/` 和启动脚本。目标机只需 Java 17 与 MySQL 8：解压后修改数据库配置，执行 `start.sh` 或 `start.ps1`，浏览器访问 `http://服务器IP:8080`，使用 `admin / admin` 登录并修改密码。完整步骤见 [部署运维说明书 6.2](docs/delivery/08-部署运维说明书.md)。

### 准备元数据库和密钥

先在 MySQL 中创建 `governance` 空数据库，并为应用账号授予该库的建表、变更结构及读写权限。Flyway 首次启动时创建表结构；使用已有数据库前请先备份。

生成一次 32 字节随机密钥并保存其 Base64 值，例如 PowerShell：

```powershell
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$keyBytes = New-Object byte[] 32
$rng.GetBytes($keyBytes)
[Convert]::ToBase64String($keyBytes)
```

### 启动后端

```sh
export GOVERNANCE_DB_URL=jdbc:mysql://localhost:3306/governance
export GOVERNANCE_DB_USER=your_database_user
export GOVERNANCE_DB_PASSWORD=your_database_password
export GOVERNANCE_CREDENTIAL_KEY=your_base64_encoded_32_byte_key
cd backend
mvn spring-boot:run
```

以上为 Bash 示例。Windows PowerShell 使用 `$env:GOVERNANCE_DB_URL = "jdbc:mysql://localhost:3306/governance"`，其余三个变量同样以 `$env:变量名 = "值"` 设置，再运行 `cd backend` 和 `mvn spring-boot:run`。这些环境变量只作用于当前终端会话。

后端启动时 Flyway 自动执行元数据库迁移。`GOVERNANCE_CREDENTIAL_KEY` 是 32 字节随机密钥的 Base64 编码，需跨重启保持一致并妥善备份；丢失后无法解密已保存的数据源密码。

### 启动前端

另开终端：

```sh
cd frontend
npm install
npm run dev
```

访问 Vite 开发服务器（默认 `http://localhost:5173`），开发服务器将 `/api` 代理至本机 8080 端口。

### 验证命令

```sh
mvn -f backend/pom.xml test
node --test frontend/tests/*.test.js
npm --prefix frontend run build
```

自动化单元及接口测试主要使用 H2；MySQL 8.0.33 已验证元数据库迁移和基础工作流持久化，业务源/目标数据库的完整兼容性仍待验证。

### 任务编排端到端演示

本地已验证的真实闭环（MySQL 3307）：在“数据处理 · 任务编排”新增任务 → 拖入 `MySQL 来源 → 字段映射 → MySQL 写入(UPSERT)` → 保存草稿 → 校验 → 发布 → 运行；运行控制台显示逐节点状态与日志，目标表可查到映射后的数据，重跑不产生重复（UPSERT 幂等）。

接口调用需要先登录并处理会话与 CSRF；任务 ID、草稿 revision 和定义应使用实际返回值。具体接口及请求结构参见 [接口设计说明书](docs/delivery/05-接口设计说明书.md) 和后端控制器。

相关配置：`governance.orch.max-artifact-rows`（节点内存交接行数上限，默认 50000）、`governance.http.allowed-hosts`（HTTP 来源/推送主机白名单，默认拒绝内部网络）。

## 默认管理员

MySQL 迁移 `V47__default_admin.sql` 会确保内置管理员 `admin / admin` 存在，并绑定平台管理员角色与全部权限。这是当前开发环境的硬性要求；登录后请通过个人中心修改密码。

`BootstrapCommand` 仍保留用于自定义管理员的空库初始化，但要求 `users` 表为空；由于 V47 会写入默认管理员，正常启动后无需再执行该命令。

## 配置说明

| 环境变量 | 默认值 | 说明 |
| :--- | :--- | :--- |
| `GOVERNANCE_DB_URL` | 无（必填） | 元数据库 JDBC 连接地址 |
| `GOVERNANCE_DB_USER` | 无（必填） | 元数据库用户名 |
| `GOVERNANCE_DB_PASSWORD` | 无（必填） | 元数据库密码 |
| `GOVERNANCE_CREDENTIAL_KEY` | 无（必填） | 32 字节随机密钥的 Base64 编码，用于加密数据源凭据，需跨重启保持一致 |
| `GOVERNANCE_DRIVER_DIR` | `./drivers` | 业务数据源驱动目录，内置驱动启动时自动释放注册，上传驱动持久保存，需随部署一起备份 |
| `GOVERNANCE_SESSION_TIMEOUT` | `30m` | 用户会话超时时间 |
| `GOVERNANCE_QUERY_MAX_CONCURRENCY` | `8` | 受控查询、报表及数据服务共用的并发上限，超出时请求立即失败 |
| `GOVERNANCE_QUERY_TIMEOUT_SECONDS` | `30` | 查询超时（秒），由 JDBC 驱动执行，实际取消效果依赖数据库和驱动 |
| `GOVERNANCE_QUERY_MAX_ROWS` | `1000` | 单次查询返回行数上限 |
| `GOVERNANCE_EXECUTION_MAX_CONCURRENT` | `8` | 批处理任务及工作流节点共用的执行并发上限（1–64），不包含持续增量同步；等待执行配额的实例当前可能显示为运行中 |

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
