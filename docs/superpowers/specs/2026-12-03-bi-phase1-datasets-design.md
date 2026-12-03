# 「BI报表」阶段一：BI 基础设施与数据集（Dataset）设计说明书

## 1. 背景、目标与商用合规策略

### 1.1 建设目标
在现有数据治理平台中新增一级导航菜单 **「BI报表」**，参考开源 BI 产品 DataEase 的核心产品形态与交互体验，通过**四个连续交付阶段**完整实现 BI 分析能力，并 100% 复用当前项目已有的多数据源连接、驱动管理、元数据探测、RBAC 权限与操作审计体系。

本文档定义**阶段一：BI 基础设施与数据集（Dataset）**的完整架构与设计契约。

### 1.2 开源协议与商用合规红线
经核实，DataEase 开源仓库采用 **GPLv3 + 附加条款（限制移除或修改其前端 LOGO 与版权信息）**。为确保本平台可合法用于商业交付与闭源发行：

- **严禁复制源码与素材**：不得直接复制、改写或搬运 DataEase 的任何 Java/Vue/JS/CSS 源码、图标、样式文件或内置资源；所有前后端业务代码均采取**净室独立原创**实现。
- **仅使用宽松许可（MIT / Apache-2.0）依赖库**：
  - **后端（阶段一新增）**：`org.apache.calcite:calcite-core:1.42.0`（Apache-2.0），复用项目已有的 JSqlParser 4.9（Apache-2.0）、Spring Boot JDBC（Apache-2.0）与各数据库 JDBC 驱动。
  - **前端（阶段一）**：复用项目已有的 Vue 3.5（MIT）、Element Plus（MIT）、Monaco Editor（MIT）。
  - **前端（后续阶段按需引入）**：ECharts 6（Apache-2.0，项目已内置）、`@antv/s2`（MIT，阶段二透视表/明细表）、`grid-layout-plus`（MIT，阶段二仪表板网格）、`html-to-image` + `jspdf`（MIT，阶段四导出）。

### 1.3 四阶段总体规划（阶段边界）

| 阶段 | 范围 | 说明 |
| :--- | :--- | :--- |
| **阶段一（本文档）** | **BI 基础设施与数据集** | 新增「BI报表」一级菜单与「数据集」二级菜单；文件夹/数据集目录树；复用现有数据源的单表/同源多表/跨源多表可视化 Join；自定义 SQL 数据集；维度/指标分类与计算字段；基于 Apache Calcite 联邦 + 单源直推的双路径查询引擎；实时预览与权限审计。 |
| **阶段二** | 图表引擎与仪表板 | 新增「仪表板」二级菜单；拖拽式图表设计器（维度/指标轴、聚合/过滤/排序、ECharts 全套图表 + `@antv/s2` 明细/透视表）；`grid-layout-plus` 网格画布；过滤组件；图表联动、下钻与跳转；全屏预览。 |
| **阶段三** | 数据大屏（DataV） | 新增「数据大屏」二级菜单；像素级自由定位画布、标尺/参考线/吸附对齐、图层管理、大屏主题与装饰组件、自适应缩放投屏。 |
| **阶段四** | 导出、分享与模板 | 新增「模板管理」二级菜单；图表/仪表板/大屏导出（PNG/PDF/Excel）；公共链接分享（密码、有效期与只读访问控制）；模板保存与复用。 |

---

## 2. 阶段一模块架构与数据源复用边界

### 2.1 后端包结构
在 `backend/src/main/java/com/example/governance/` 下新增独立顶层包 `bi`，不改动现有 `assets`、`query`、`report`、`serviceapi` 模块的业务行为：

- `com.example.governance.bi.dataset`
  - `BiDatasetGroupStore`：文件夹与数据集树节点存储（增删改查、移动、同级重名校验、防环检测）。
  - `BiDatasetStore`：数据集主表、表/SQL 节点明细表、字段与计算字段明细表的事务性读写与字段同步。
  - `BiDatasetController`：提供 `/api/bi/datasets/**` REST API，处理参数校验、权限边界校验与 `AuditLog` 记录。
- `com.example.governance.bi.engine`
  - `BiSqlGuard`：基于 JSqlParser 4.9 与 Apache Calcite `SqlParser` 的双重只读 SQL 与表达式安全校验器。
  - `BiDatasetSqlBuilder`：将结构化 `union_json` 关联树与计算字段编译为规范化 SQL（支持单源方言与 Calcite 联邦方言）。
  - `BiQueryEngine`：智能执行路由器——同源数据集走原库直推（`SINGLE_SOURCE`），跨源数据集走 Apache Calcite `JdbcSchema` 联邦查询（`FEDERATED`）。
  - `BiDialect`：统一封装 MySQL 5/8、PostgreSQL、Oracle、SQL Server、H2 的标识符引用符、分页/限流包装与 SQL 解析方言。

### 2.2 数据源复用与引用保护
- **连接与元数据完全复用**：
  - 数据源清单读取复用 `DataSourceStore.list()` / `find(id)`；
  - 表、视图与列元数据探测复用 `DatabaseInspector.tables(...)` / `columns(...)`；
  - SQL 查询与 Calcite `JdbcSchema` 注册直接复用 `ExecutionDataSourceProvider.get(sourceId)` 获取受控 `javax.sql.DataSource`，**BI 模块绝不复制、缓存或暴露数据库明文密码**。
- **数据源删除保护**：
  - 修改 `DataSourceStore.deleteUnused(long id)`，在删除数据源前补充检查 `SELECT COUNT(*) FROM bi_dataset_tables WHERE source_id = ?`。若被任一 BI 数据集引用，则抛出 `IllegalStateException("Data source is referenced by a BI dataset")`，由 `DataSourceController` 映射为 HTTP `409 Conflict` 返回给前端。

---

## 3. 菜单、RBAC 权限、审计与数据模型

### 3.1 Flyway 双库迁移（V47）
严格遵循项目双库兼容要求，同步新增：
- `backend/src/main/resources/db/migration/V47__bi_datasets.sql`（PostgreSQL / H2 兼容语法）
- `backend/src/main/resources/db/mysql/V47__bi_datasets.sql`（MySQL 8 语法，使用 `AUTO_INCREMENT`、`LONGTEXT`、`TIMESTAMP NULL` 及表级 `FOREIGN KEY` 声明）

### 3.2 菜单与图标注册
1. **前端图标**：在 `frontend/src/menu-icons.js` 新增原创矢量路径 `bi`（如仪表盘/分析柱图组合图标）及 `biDataset`（数据集图标）。
2. **数据库 `menus` 记录（V47 幂等插入）**：
   - 一级目录菜单：`name = 'BI报表'`, `menu_type = 'D'`, `route_path = '/bi'`, `component = 'bi'`, `permission = ''`, `icon = 'bi'`, `sort_order = 55`, `visible = TRUE`, `enabled = TRUE`。
   - 二级页面菜单：`parent_id = <BI报表.id>`, `name = '数据集'`, `menu_type = 'M'`, `route_path = '/bi/datasets'`, `component = 'bi/datasets'`, `permission = ''`, `icon = 'biDataset'`, `sort_order = 10`, `visible = TRUE`, `enabled = TRUE`。
   - 默认在 `role_menus` 中为管理员角色（`role_id = 1`）授予上述两个菜单。

### 3.3 代码级权限注册（`PermissionCatalog`）与审计注册（`AuditCatalog`）
项目由 `PermissionAuthorizationManager` 依据 `PermissionCatalog` 进行代码级强制鉴权，V47 仅同步描述目录与默认角色授权，二者必须完全一致：

1. **`PermissionCatalog` 新增模块 `bi.dataset`（模块名：`BI数据集`）**：
   - `bi.dataset.read`（查看）：读取数据集目录树、数据集定义与数据源列表
   - `bi.dataset.create`（新增）：创建文件夹与数据集
   - `bi.dataset.update`（修改）：修改文件夹、数据集定义、字段配置与同步字段
   - `bi.dataset.delete`（删除）：删除文件夹与数据集
   - `bi.dataset.preview`（预览）：执行数据集实时预览、SQL 解析与计算字段校验
   - 同步在 `moduleForComponent` / `modulesForComponent` 注册 `"bi"` 与 `"bi/datasets"` 映射到 `bi.dataset`；并在 V47 写入 `permission_catalog`（`sort_order` 601~605）并授予 `role_id = 1`。

2. **`AuditCatalog` 新增动作与对象类型**：
   - 动作：`bi.dataset.folder.create`（新增BI数据集目录）、`bi.dataset.folder.update`（修改BI数据集目录）、`bi.dataset.folder.delete`（删除BI数据集目录）、`bi.dataset.create`（新增BI数据集）、`bi.dataset.update`（修改BI数据集）、`bi.dataset.delete`（删除BI数据集）、`bi.dataset.sync`（同步BI数据集字段）。
   - 对象类型：`bi_dataset_folder`（BI数据集目录）、`bi_dataset`（BI数据集）。

### 3.4 数据库表结构设计

#### 表 1：`bi_dataset_groups`（目录与数据集树节点）
| 字段名 | 类型（PG/H2 / MySQL） | 约束与说明 |
| :--- | :--- | :--- |
| `id` | `BIGINT IDENTITY` / `BIGINT AUTO_INCREMENT` | 主键 |
| `parent_id` | `BIGINT NULL` | 父目录 ID，根节点为 `NULL`，外键引用 `bi_dataset_groups(id)` |
| `name` | `VARCHAR(128) NOT NULL` | 节点名称（同级 `parent_id` + `node_type` 下不可重名） |
| `node_type` | `VARCHAR(16) NOT NULL` | `CHECK (node_type IN ('FOLDER', 'DATASET'))` |
| `sort_order` | `INTEGER NOT NULL DEFAULT 0` | 同级排序号 |
| `owner_id` | `BIGINT NOT NULL` | 外键引用 `users(id)` |
| `created_at` | `TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP` | 创建时间 |
| `updated_at` | `TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP` | 更新时间 |

#### 表 2：`bi_datasets`（数据集主表）
| 字段名 | 类型（PG/H2 / MySQL） | 约束与说明 |
| :--- | :--- | :--- |
| `id` | `BIGINT IDENTITY` / `BIGINT AUTO_INCREMENT` | 主键 |
| `group_id` | `BIGINT NOT NULL UNIQUE` | 1:1 关联 `bi_dataset_groups(id)`（`ON DELETE CASCADE`） |
| `name` | `VARCHAR(160) NOT NULL` | 数据集名称（与树节点同步） |
| `description` | `VARCHAR(1000) NOT NULL DEFAULT ''` | 数据集描述 |
| `mode` | `VARCHAR(24) NOT NULL` | `CHECK (mode IN ('SINGLE_SOURCE', 'FEDERATED'))` |
| `union_json` | `TEXT` / `LONGTEXT` `NOT NULL` | 结构化关联树 JSON |
| `sql_params_json` | `TEXT` / `LONGTEXT` `NOT NULL` | SQL 参数定义与默认值 JSON 数组 |
| `created_by` | `BIGINT NOT NULL` | 外键引用 `users(id)` |
| `created_at` | `TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP` | 创建时间 |
| `updated_at` | `TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP` | 更新时间 |

#### 表 3：`bi_dataset_tables`（数据集表/SQL 节点明细）
| 字段名 | 类型（PG/H2 / MySQL） | 约束与说明 |
| :--- | :--- | :--- |
| `id` | `BIGINT IDENTITY` / `BIGINT AUTO_INCREMENT` | 主键 |
| `dataset_id` | `BIGINT NOT NULL` | 外键 `bi_datasets(id) ON DELETE CASCADE` |
| `node_key` | `VARCHAR(64) NOT NULL` | 画布节点唯一标识（如 `n_1`），联合 `(dataset_id, node_key)` 唯一 |
| `source_id` | `BIGINT NOT NULL` | 外键 `data_sources(id)`（禁止级联删除） |
| `table_type` | `VARCHAR(16) NOT NULL` | `CHECK (table_type IN ('DB', 'SQL'))` |
| `catalog_name` | `VARCHAR(255)` | DB 表 catalog |
| `schema_name` | `VARCHAR(255)` | DB 表 schema |
| `table_name` | `VARCHAR(255)` | DB 表名（`table_type='DB'` 时必填） |
| `sql_text` | `TEXT` / `LONGTEXT` | 自定义 SQL（`table_type='SQL'` 时必填） |
| `alias` | `VARCHAR(64) NOT NULL` | SQL 编译别名（如 `t1`, `t2`） |

#### 表 4：`bi_dataset_fields`（字段与计算字段定义）
| 字段名 | 类型（PG/H2 / MySQL） | 约束与说明 |
| :--- | :--- | :--- |
| `id` | `BIGINT IDENTITY` / `BIGINT AUTO_INCREMENT` | 主键 |
| `dataset_id` | `BIGINT NOT NULL` | 外键 `bi_datasets(id) ON DELETE CASCADE` |
| `table_node_key` | `VARCHAR(64)` | 所属表节点 `node_key`；计算字段为 `NULL` |
| `origin_name` | `VARCHAR(255) NOT NULL` | 原始列名（或计算字段内部唯一标识 `calc_1`） |
| `display_name` | `VARCHAR(255) NOT NULL` | 展示名称（同数据集内不可重复） |
| `data_type` | `VARCHAR(16) NOT NULL` | `CHECK (data_type IN ('TEXT', 'NUMBER', 'TIME', 'BOOLEAN'))` |
| `field_group` | `VARCHAR(16) NOT NULL` | `CHECK (field_group IN ('DIMENSION', 'MEASURE'))` |
| `is_calculated` | `BOOLEAN NOT NULL DEFAULT FALSE` | 是否为计算字段 |
| `expression` | `TEXT` / `LONGTEXT` | 计算字段表达式（`is_calculated=TRUE` 时必填） |
| `checked` | `BOOLEAN NOT NULL DEFAULT TRUE` | 是否在下游输出/可用 |
| `sort_order` | `INTEGER NOT NULL DEFAULT 0` | 展示排序 |

### 3.5 核心 JSON 结构规范

#### `union_json` 结构（树形关联定义，消除二义性）
每个 `union_json` 对象为关联树的根节点，结构递归定义如下：
```json
{
  "nodeKey": "n_1",
  "sourceId": 1,
  "tableType": "DB",
  "catalogName": null,
  "schemaName": "sales_db",
  "tableName": "orders",
  "sqlText": null,
  "alias": "t1",
  "children": [
    {
      "nodeKey": "n_2",
      "sourceId": 2,
      "tableType": "SQL",
      "catalogName": null,
      "schemaName": null,
      "tableName": null,
      "sqlText": "SELECT id, name, region FROM customers WHERE status = 'ACTIVE'",
      "alias": "t2",
      "joinType": "LEFT",
      "joinFields": [
        { "leftField": "customer_id", "rightField": "id" }
      ],
      "children": []
    }
  ]
}
```
- **模式判定规则**：后端遍历 `union_json` 全部节点的 `sourceId` 去重集合；`distinctSourceIds.size() == 1` 时判定 `mode = 'SINGLE_SOURCE'`，`> 1` 时判定 `mode = 'FEDERATED'`。无需前端手动指定，避免状态不一致。
- **节点上限**：单数据集最多支持 **16** 个关联节点；每个 `joinType` 仅允许 `INNER`、`LEFT`、`RIGHT`；`joinFields` 至少包含 1 对有效字段，且左右字段必须存在于对应父/子节点输出列中。

#### `sql_params_json` 结构（SQL 命名参数定义）
```json
[
  {
    "name": "start_date",
    "type": "TEXT",
    "defaultValue": "2026-01-01",
    "description": "统计起始日期"
  }
]
```
- 参数在自定义 SQL 中统一以 `${paramName}` 占位；`type` 仅允许 `TEXT`、`NUMBER`、`TIME`、`BOOLEAN`。

---

## 4. Calcite 联邦查询引擎与安全设计

### 4.1 Maven 依赖与兼容性管理
在 `backend/pom.xml` 新增：
```xml
<dependency>
    <groupId>org.apache.calcite</groupId>
    <artifactId>calcite-core</artifactId>
    <version>1.42.0</version>
</dependency>
```
实施时需执行 `mvn dependency:tree` 核对 `calcite-core` 传递引入的 Jackson、SLF4J、Janino 等版本，必要时通过 `<exclusions>` 与 Spring Boot 3.5.8 BOM 对齐，防止类加载或日志桥接冲突。

### 4.2 只读安全校验（`BiSqlGuard`）
1. **自定义 SQL 节点校验**：
   - 将 `${param}` 替换为合法类型占位字面量后，依次经 JSqlParser 4.9 与 Calcite `SqlParser` 解析。
   - 拒绝多语句（分号分隔的多条 AST）、拒绝除 `Select` / `SetOperation`（`UNION`/`UNION ALL`）/ `WithItem` 之外的一切语句（严禁 `INSERT/UPDATE/DELETE/MERGE/CREATE/ALTER/DROP/TRUNCATE/CALL/EXEC/GRANT/REVOKE`）。
   - 拒绝常见危险函数调用（如 `SLEEP`、`BENCHMARK`、`LOAD_FILE`、`INTO OUTFILE`、`PG_SLEEP`、`XP_CMDSHELL`、`UTL_HTTP` 等）。
2. **SQL 参数绑定与转义**：
   - 所有 `${paramName}` 必须已在 `sql_params_json` 中声明；运行时参数值按声明类型严格校验（`NUMBER` 必须为合法数值、`BOOLEAN` 必须为 `true/false`、`TIME` 按标准日期时间格式校验、`TEXT` 做单引号转义或走预编译绑定），严禁未转义直接拼接。
3. **计算字段表达式校验**：
   - 仅允许引用当前数据集内已存在的非计算字段名（以 `[field_name]` 标记，由编译器解析并映射为带表别名的合法列引用），以及白名单内的标准 SQL 标量/聚合函数（`CASE WHEN ... END`、`COALESCE`、`ROUND`、`ABS`、`UPPER`、`LOWER`、`SUBSTRING`、`TRIM`、`CONCAT`、`CAST`、`SUM`、`AVG`、`COUNT`、`MIN`、`MAX` 等）。
   - 将表达式嵌入 `SELECT <expr> AS __calc_check FROM (...)` 交由 SQL Parser 解析校验，拒绝子查询注入、分号和非法符号。

### 4.3 关联树 SQL 编译与双路径执行（`BiQueryEngine`）

#### 编译流程（`BiDatasetSqlBuilder`）
1. 为每个节点分配唯一、安全的引用别名（`t1`, `t2`, ...），禁止将用户输入直接作为未转义标识符拼入 SQL。
2. 对 `tableType='DB'` 节点，按方言生成规范化的 `catalog.schema.table` 或 `schema.table` 引用；对 `tableType='SQL'` 节点，在通过 `BiSqlGuard` 与参数替换后包裹为 `( <subquery> ) AS t_k`。
3. 递归展开 `children` 生成 `INNER JOIN / LEFT JOIN / RIGHT JOIN ... ON t_parent.col = t_child.col [AND ...]`。
4. 外层投影：遍历 `fields` 中 `checked = true` 的字段，物理字段输出 `t_k."origin_name" AS "field_alias"`，计算字段输出 `<compiled_expr> AS "field_alias"`（外层列别名采用安全内部列键或转义后别名）。

#### 双路径执行路由
- **路径 A：`SINGLE_SOURCE`（单数据源直推）**
  - 当所有表节点均来自同一个 `sourceId` 时，使用对应数据源的 `BiDialect`（MySQL / PostgreSQL / Oracle / SQL Server / H2）生成目标方言 SQL。
  - 统一在外层包裹安全分页/行数上限（MySQL/PostgreSQL/H2: `LIMIT ?`，SQL Server: `SELECT TOP (?) ...`，Oracle: `FETCH FIRST ? ROWS ONLY` 或 `ROWNUM <= ?`）。
  - 通过 `ExecutionDataSourceProvider.get(sourceId).getConnection()` 直接执行，`Statement.setQueryTimeout(30)`，`Statement.setMaxRows(limit)`，默认 `limit = 100`，允许范围 `1 ~ 1000`。
- **路径 B：`FEDERATED`（Apache Calcite 跨数据源联邦）**
  - 使用 `DriverManager.getConnection("jdbc:calcite:", props)`（配置 `caseSensitive = false`, `unquotedCasing = TO_LOWER`）打开独立 Calcite 会话。
  - 按 `union_json` 中涉及的去重 `sourceId` 列表，通过 `ExecutionDataSourceProvider.get(sourceId)` 获取 `DataSource`，为每个数据源创建 `JdbcSchema` 并挂载为 `DS_<sourceId>`。
  - 若存在 `tableType='SQL'` 的节点：将其封装为 Calcite 内联子查询表（或在单源内部先以子查询形态包装；对于含特定源库方言的复杂 SQL 节点，先在目标源库通过 `JdbcSchema` 下推或使用 Calcite `ViewTable` 包装），由 Calcite 优化器自动完成投影/过滤下推及内存级跨库 Join。
  - 外层使用 Calcite 标准 ANSI SQL `LIMIT ?` 限制返回行数，设置查询超时（30 秒）与最大行保护（`maxRows = limit`）。
  - 会话及底层连接在 `try-with-resources` 中确保释放，防止连接泄漏。

### 4.4 错误处理与凭据脱敏
- 捕获 `SQLException`、解析异常与超时异常后，统一剔除可能出现的密码、JDBC URL 凭据参数，返回可读的中文业务异常信息：
  - SQL 语法或安全拦截错误 → HTTP `400 Bad Request`
  - 无权限 → HTTP `403 Forbidden`
  - 数据集或数据源不存在 → HTTP `404 Not Found`
  - 删除被引用节点或重名冲突 → HTTP `409 Conflict`
  - 查询超时 → HTTP `504 Gateway Timeout`（或带明确提示的业务错误响应）

---

## 5. REST API 契约（前缀 `/api/bi/datasets`）

所有接口均须在 `PermissionCatalog` 中逐一注册路由映射，拒绝未登记路由。

| 方法与路径 | 所需权限 | 说明 |
| :--- | :--- | :--- |
| `GET /api/bi/datasets/tree?keyword=` | `bi.dataset.read` | 返回目录树列表（含文件夹与数据集摘要、`mode`、更新时间） |
| `POST /api/bi/datasets/folders` | `bi.dataset.create` | 新建文件夹（`parentId`, `name`） |
| `PUT /api/bi/datasets/folders/{id}` | `bi.dataset.update` | 重命名或移动文件夹（校验无循环引用与同级重名） |
| `DELETE /api/bi/datasets/folders/{id}` | `bi.dataset.delete` | 删除空文件夹（若含子目录或数据集则返回 `409`） |
| `GET /api/bi/datasets/sources` | `bi.dataset.read` | 复用 `DataSourceStore`，返回可用数据源概要（`id`, `name`, `type`, `database`） |
| `GET /api/bi/datasets/sources/{sourceId}/tables` | `bi.dataset.read` | 复用 `DatabaseInspector.tables`，返回表/视图列表 |
| `GET /api/bi/datasets/sources/{sourceId}/columns` | `bi.dataset.read` | 参数 `catalog`, `schema`, `table`，返回列清单及自动推断的 `dataType` 与 `DIMENSION`/`MEASURE` |
| `GET /api/bi/datasets/{id}` | `bi.dataset.read` | 获取数据集完整定义（基本信息、`mode`、`union`, `sqlParams`, `fields`） |
| `POST /api/bi/datasets` | `bi.dataset.create` | 创建数据集（在目录树插入 `DATASET` 节点并持久化主表、表节点与字段） |
| `PUT /api/bi/datasets/{id}` | `bi.dataset.update` | 更新数据集定义、关联树、参数及字段配置 |
| `DELETE /api/bi/datasets/{id}` | `bi.dataset.delete` | 删除数据集及其关联树节点 |
| `POST /api/bi/datasets/{id}/sync-fields` | `bi.dataset.update` | 重新探测所有 `DB` 表节点及 `SQL` 节点列变化，增量追加新字段、保留已有 `displayName`/计算字段，并标记失效物理字段 |
| `POST /api/bi/datasets/preview` | `bi.dataset.preview` | 传入草稿 `union` + `sqlParams` + `fields` + `paramValues` + `limit`（默认 100，最大 1000），返回 `{ columns, rows, totalElapsedMs, executedMode }` |
| `POST /api/bi/datasets/sql/parse-fields` | `bi.dataset.preview` | 传入 `sourceId`、`sqlText`、`sqlParams`、`paramValues`，执行安全校验并用 `LIMIT 0`/`ResultSetMetaData` 解析输出列与类型 |
| `POST /api/bi/datasets/calc-field/validate` | `bi.dataset.preview` | 传入草稿数据集上下文与待校验计算字段表达式，返回校验是否通过及推断类型 |

---

## 6. 前端界面与交互设计（严格遵循 `AGENTS.md`）

### 6.1 前端文件结构
在 `frontend/src/` 下新增独立目录 `bi/`，并在 `frontend/src/App.vue` 中挂载 `section === 'bi'`（当 `groupPages.bi === 'datasets'` 或默认时渲染 `BiDatasets`）：
- `frontend/src/bi/BiDatasets.vue`：数据集主工作台（双栏目录树 + 浏览详情 + 打开编辑态）
- `frontend/src/bi/BiDatasetEditor.vue`：全屏/抽屉式数据集建模工作台（左侧选表 + 中上 Join 画布 + 中下预览与字段管理）
- `frontend/src/bi/BiJoinCanvas.vue`：可视化多表关联画布（树形/连线卡片展示、Join 类型切换与关联字段对配置弹框）
- `frontend/src/bi/BiSqlEditorDialog.vue`：自定义 SQL 数据集编辑器（复用 `SqlMonaco.vue`、SQL 参数表、自动解析输出字段与试跑预览）
- `frontend/src/bi/BiFieldManager.vue`：维度/指标分组字段表、内联改名、显隐开关、类型转换与计算字段编辑器弹框
- `frontend/src/bi/bi-dataset-api.js`：统一封装 `/api/bi/datasets/**` 请求（使用 `authorizedRequest`）
- `frontend/src/bi/bi-dataset-model.js`：关联树操作、字段维度/指标推断、SQL `${param}` 正则提取等纯函数逻辑（便于单测）

### 6.2 严格遵守项目界面规范（`AGENTS.md`）
1. **左侧目录树面板**：
   - 桌面端宽度 `260px`，使用 Flex/Grid 拉伸填满工作区内容高度，面板与树容器均设置 `min-height: 0`，节点过多时仅在树内部纵向滚动；不超出工作区下沿。
   - 窄屏下切换为上下布局，目录树设置合理最大高度并内部滚动。
   - 节点支持右键/悬浮操作菜单：新建子文件夹、新建数据集、重命名、删除。
2. **列表工具栏**：
   - 数据预览与字段管理上方工具栏采用左右两区 Flex 布局：左侧放置筛选输入框/条件与「查询」按钮（文本输入框支持回车触发）；右侧放置操作按钮（如同步字段、新增计算字段、导出/刷新，主新增按钮统一使用「新增」文案）。
3. **删除确认**：
   - 文件夹删除、数据集删除、计算字段删除及画布节点移除（带子节点确认）统一使用 `ElMessageBox.confirm(..., { type: 'warning' })` 模态弹框，不使用气泡确认（`el-popconfirm`）；标题明确「删除 + 对象名称」，正文说明影响（如删除数据集将清除其关联配置与字段设置）；用户取消、关闭或按 Escape 时不得发起删除请求。
4. **列表分页**：
   - 预览数据表置于全高工作区面板内，表格区域 `flex: 1; min-height: 0` 填充剩余空间，分页条作为底部页脚贴合工作区下沿对齐（不固定到浏览器视口）。

### 6.3 典型用户交互流程
1. **浏览数据集**：左侧点击数据集 → 右侧切换「数据预览」「字段管理」「关联关系」三个页签查看详情。
2. **新建/编辑数据集**：
   - 点击左侧工具栏「新增」或右侧「编辑」进入 `BiDatasetEditor`；
   - 左栏下拉切换已配置的任意数据源（可先从 MySQL 拖入 `orders`，再切换 PostgreSQL 拖入 `customers` 实现跨库联邦），或点击「+ 自定义 SQL」通过 Monaco 编写查询并解析字段；
   - 中上画布点击节点间连线标签（如 `LEFT` / `INNER`）打开配置弹框，选择关联类型及一对或多对关联列；
   - 中下部点击「运行预览」实时查看前 100/500 行数据及执行模式徽标（`单源直推` 或 `Calcite 联邦`）；在字段区可调整维度/指标、显示名称或新增计算字段，最后点击「保存」。

---

## 7. 测试与验收标准

### 7.1 后端测试（`mvn test`）
1. **`BiSqlGuardTest`**：
   - 验证合法 `SELECT`、`WITH CTE`、`UNION ALL` 放行；
   - 验证 `INSERT`、`UPDATE`、`DELETE`、`DROP`、分号多语句、危险函数及未声明 `${param}` 全部被拦截；
   - 验证计算字段 `[col]` 引用替换与危险表达式拦截。
2. **`BiQueryEngineTest`**：
   - 在测试内创建两个独立 H2 内存数据库实例（模拟异构跨源环境）：
     - 验证**单数据源**：单表、同源多表 Join、SQL 节点、计算字段正确执行并返回 `SINGLE_SOURCE`；
     - 验证**跨数据源联邦**：两个不同 H2 数据源通过 Calcite `JdbcSchema` 完成 `LEFT JOIN` / `INNER JOIN` 及计算字段计算并返回 `FEDERATED`；
     - 验证 SQL 参数注入绑定、行数上限（`limit`）生效与异常信息脱敏（不泄露密码）。
3. **`BiDatasetControllerTest`**：
   - 验证文件夹 CRUD、非空文件夹删除返回 `409`、重名冲突返回 `409`；
   - 验证数据集创建/读取/更新/删除、`sync-fields` 增量同步、`preview` 与 `sql/parse-fields`；
   - 验证 RBAC 权限拦截（无对应权限返回 `403`）、审计日志落库，以及引用了数据源的 BI 数据集能正确阻止 `DELETE /api/data-sources/{id}`（返回 `409`）。
4. **Flyway 迁移校验**：
   - 验证 `db/migration/V47__bi_datasets.sql` 在 H2/PostgreSQL 模式及 `db/mysql/V47__bi_datasets.sql` 在 MySQL 8 语法检查下均无错误。

### 7.2 前端测试与构建验收
1. **`frontend/tests/bi-dataset.test.js`**：
   - 测试 `bi-dataset-model.js` 的关联树增删节点、模式自动推导（`SINGLE_SOURCE` vs `FEDERATED`）、维度/指标类型推断、`${param}` 参数提取去重。
2. **构建与端到端联调验收**：
   - 运行 `npm --prefix frontend run build` 通过且无错误；
   - 登录后左侧导航可见「BI报表 → 数据集」；
   - 完整走通：新建文件夹 → 新建跨数据源（或同源多表 + 自定义 SQL）数据集 → 配置 Join 条件 → 新增计算字段 → 运行预览 → 保存 → 刷新回显 → 同步字段 → 删除数据集与文件夹。
