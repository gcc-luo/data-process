# 「BI报表」阶段二：图表引擎与仪表板（Dashboard）设计说明书

## 1. 背景、目标与商用合规策略

### 1.1 建设目标
在阶段一「BI报表 → 数据集」的基础上，构建 **「BI报表 → 仪表板」** 完整分析与可视化能力，对标 DataEase 的拖拽式图表设计器与仪表板交互体验，复用阶段一数据集的**单源直推 + Apache Calcite 跨源联邦**查询底座。

### 1.2 开源协议与商用合规
延续阶段一「净室原创业务代码 + MIT / Apache-2.0 宽松许可组件」原则：
- **严禁复制 DataEase 源码、样式或图标素材**。
- **前端依赖（全部 MIT / Apache-2.0）**：
  - `echarts` 6.0.0（Apache-2.0，项目已内置）：柱状图、堆叠柱状图、条形图、折线图、面积图、饼图/环图、散点图、雷达图、漏斗图、仪表盘、双轴组合图。
  - `@antv/s2`（MIT，阶段二新增）：高性能明细表与多维交叉透视表。
  - `grid-layout-plus`（MIT，阶段二新增）：Vue 3 响应式网格拖拽缩放画布。
- **后端依赖**：复用阶段一 Apache Calcite 1.42.0、JSqlParser 4.9 与 Spring JDBC（全部 Apache-2.0）。

---

## 2. 菜单、RBAC 权限、审计与数据模型（Flyway V49）

### 2.1 Flyway 双库迁移（V49）
同步新增：
- `backend/src/main/resources/db/migration/V49__bi_dashboards.sql`（PostgreSQL / H2 语法）
- `backend/src/main/resources/db/mysql/V49__bi_dashboards.sql`（MySQL 8 语法，使用 `AUTO_INCREMENT`、`LONGTEXT` 及表级 `FOREIGN KEY` 声明）

### 2.2 菜单与图标
- 前端 [menu-icons.js](file:///d:/ai-agent/data-process/frontend/src/menu-icons.js) 新增原创图标 `biDashboard`（标签：`仪表板`）。
- 在 `menus` 中为一级菜单 `BI报表`（`component = 'bi'`）新增二级页面菜单：
  - `name = '仪表板'`, `menu_type = 'M'`, `route_path = '/bi/dashboards'`, `component = 'bi/dashboards'`, `icon = 'biDashboard'`, `sort_order = 5`（排在 `数据集` `sort_order = 10` 之前）。
  - 为 `role_id = 1` 授予该菜单访问权。

### 2.3 权限目录与审计注册
1. **`PermissionCatalog` 新增模块 `bi.dashboard`（模块名：`BI仪表板`）**：
   - `bi.dashboard.read`（查看，606）
   - `bi.dashboard.create`（新增，607）
   - `bi.dashboard.update`（修改，608）
   - `bi.dashboard.delete`（删除，609）
   - `bi.dashboard.publish`（发布，610）
   - `moduleForComponent("bi/dashboards")` -> `"bi.dashboard"`；`modulesForComponent("bi")` -> `Set.of("bi.dashboard", "bi.dataset")`。
   - 路由映射：`/api/bi/dashboards/**` 与 `/api/bi/charts/**` 逐一注册。
2. **`AuditCatalog` 新增动作与对象类型**：
   - 动作：`bi.dashboard.folder.create`、`bi.dashboard.folder.update`、`bi.dashboard.folder.delete`、`bi.dashboard.create`、`bi.dashboard.update`、`bi.dashboard.delete`、`bi.dashboard.publish`、`bi.dashboard.unpublish`、`bi.chart.create`、`bi.chart.update`、`bi.chart.delete`。
   - 对象类型：`bi_dashboard_folder`（BI仪表板目录）、`bi_dashboard`（BI仪表板）、`bi_chart`（BI图表）。

### 2.4 核心表结构

#### 表 1：`bi_dashboard_groups`（仪表板目录与树节点）
| 字段名 | 类型 | 说明 |
| :--- | :--- | :--- |
| `id` | `BIGINT` 主键 | 自增主键 |
| `parent_id` | `BIGINT NULL` | 父目录 ID（`REFERENCES bi_dashboard_groups(id)`） |
| `name` | `VARCHAR(128) NOT NULL` | 同级同类型唯一名称 |
| `node_type` | `VARCHAR(16) NOT NULL` | `CHECK (node_type IN ('FOLDER', 'DASHBOARD'))` |
| `sort_order` | `INTEGER NOT NULL DEFAULT 0` | 排序号 |
| `owner_id` | `BIGINT NOT NULL` | 外键 `users(id)` |
| `created_at` / `updated_at` | `TIMESTAMP` | 创建与更新时间 |

#### 表 2：`bi_dashboards`（仪表板主表）
| 字段名 | 类型 | 说明 |
| :--- | :--- | :--- |
| `id` | `BIGINT` 主键 | 自增主键 |
| `group_id` | `BIGINT NOT NULL UNIQUE` | 外键 `bi_dashboard_groups(id) ON DELETE CASCADE` |
| `name` | `VARCHAR(160) NOT NULL` | 仪表板名称 |
| `description` | `VARCHAR(1000) NOT NULL DEFAULT ''` | 描述 |
| `status` | `VARCHAR(16) NOT NULL DEFAULT 'DRAFT'` | `CHECK (status IN ('DRAFT', 'PUBLISHED'))` |
| `canvas_style_json` | `TEXT` / `LONGTEXT` `NOT NULL` | 主题（`light`/`dark`）、背景色、网格列数/间距/行高 |
| `layout_json` | `TEXT` / `LONGTEXT` `NOT NULL` | 网格组件列表（图表引用/过滤组件/文本组件坐标与联动配置） |
| `created_by` | `BIGINT NOT NULL` | 外键 `users(id)` |
| `created_at` / `updated_at` | `TIMESTAMP` | 创建与更新时间 |

#### 表 3：`bi_charts`（图表定义表）
| 字段名 | 类型 | 说明 |
| :--- | :--- | :--- |
| `id` | `BIGINT` 主键 | 自增主键 |
| `dashboard_id` | `BIGINT NOT NULL` | 外键 `bi_dashboards(id) ON DELETE CASCADE` |
| `dataset_id` | `BIGINT NOT NULL` | 外键 `bi_datasets(id)`（禁止级联删除，被图表引用的数据集删除返回 `409`） |
| `name` | `VARCHAR(160) NOT NULL` | 图表标题 |
| `chart_type` | `VARCHAR(32) NOT NULL` | 14 种内置图表类型标识 |
| `query_config_json` | `TEXT` / `LONGTEXT` `NOT NULL` | 维度、指标、图例/列维度、过滤、排序、下钻维度链、行数上限 |
| `style_config_json` | `TEXT` / `LONGTEXT` `NOT NULL` | 配色、图例、数据标签、坐标轴、KPI 格式、S2 表格配置、跳转配置 |
| `created_at` / `updated_at` | `TIMESTAMP` | 创建与更新时间 |

---

## 3. 后端动态聚合与查询引擎

### 3.1 包结构（`com.example.governance.bi.chart` 与 `dashboard`）
- `BiChartModels`：图表查询/样式/数据响应、仪表板详情与目录树 Record 定义。
- `BiChartSqlBuilder`：
  - 基于 `BiDatasetSqlBuilder.build(...)` 编译得到内层数据集查询 `(<dataset_sql>) _bi_ds`，提取合法输出字段白名单 `Map<String, DatasetField>`（按 `displayName` 映射，严格禁止未在数据集出力清单中的列名出现）。
  - 编译外层聚合 SQL：
    - `dimensions` + `seriesFields`（透视列/图例维度）+ 当前下钻层级替换维度（如存在 `drillPath` 且未越界，则将主维度切换为 `drillFields[drillPath.size()]`，并将已钻取层级追加为 `WHERE` 等值过滤条件）。
    - 支持维度日期粒度（`RAW` / `YEAR` / `MONTH` / `DAY`，通过按方言适配的函数或 `SUBSTRING(CAST(... AS VARCHAR(32)), 1, N)` 兼容跨库与 Calcite）。
    - `measures` 聚合：`SUM`、`AVG`、`COUNT`、`COUNT_DISTINCT`（`COUNT(DISTINCT ...)`）、`MIN`、`MAX`；若明细表无聚合（`rawMode` 或仅维度/明细列）则跳过 `GROUP BY`。
    - `filters` + `linkageFilters` + `drillPath` 过滤：支持 `EQ`、`NE`、`GT`、`GTE`、`LT`、`LTE`、`IN`、`NOT_IN`、`LIKE`、`BETWEEN`、`IS_NULL`、`IS_NOT_NULL`；全部值统一按字段 `dataType` 经过安全字面量转义（含 MySQL 反斜杠转义，杜绝注入）。
    - `sorts`：`ASC` / `DESC` 排序。
    - `limit`：默认 `1000`，允许范围 `1..5000`。
  - `buildFieldValuesSql`：为仪表板下拉过滤组件生成 `SELECT DISTINCT <col> FROM (<dataset_sql>) _bi_ds WHERE <col> IS NOT NULL [AND keyword LIKE ...] ORDER BY <col> ASC`（限制 200 条）。
- `BiChartQueryEngine`：
  - 复用阶段一 `BiDatasetStore`、`DataSourceStore` 与 `BiQueryEngine.DataSourceLookup`。
  - 自动按数据集 `SINGLE_SOURCE` 或 `FEDERATED`（Calcite `JdbcSchema` + `BI_SQL` 原生 SQL 节点物化表）路径执行，统一 30s 超时（`BiQueryTimeoutException` → `504`）与凭据脱敏。

---

## 4. REST API 契约

### 4.1 仪表板接口（`/api/bi/dashboards`）
| 方法与路径 | 权限 | 说明 |
| :--- | :--- | :--- |
| `GET /api/bi/dashboards/tree?keyword=` | `bi.dashboard.read` | 目录与仪表板树 |
| `POST /api/bi/dashboards/folders` | `bi.dashboard.create` | 新建目录 |
| `PUT /api/bi/dashboards/folders/{id}` | `bi.dashboard.update` | 重命名/移动目录 |
| `DELETE /api/bi/dashboards/folders/{id}` | `bi.dashboard.delete` | 删除空目录（非空 `409`） |
| `GET /api/bi/dashboards/{id}` | `bi.dashboard.read` | 获取仪表板详情（含下属图表列表） |
| `POST /api/bi/dashboards` | `bi.dashboard.create` | 创建仪表板 |
| `PUT /api/bi/dashboards/{id}` | `bi.dashboard.update` | 保存仪表板配置与布局 |
| `DELETE /api/bi/dashboards/{id}` | `bi.dashboard.delete` | 删除仪表板（级联清理 `bi_charts`） |
| `POST /api/bi/dashboards/{id}/publish` | `bi.dashboard.publish` | 发布仪表板 |
| `POST /api/bi/dashboards/{id}/unpublish` | `bi.dashboard.publish` | 撤回发布（回到 `DRAFT`） |

### 4.2 图表与出数接口（`/api/bi/charts`）
| 方法与路径 | 权限 | 说明 |
| :--- | :--- | :--- |
| `GET /api/bi/charts/dashboard/{dashboardId}` | `bi.dashboard.read` | 查询仪表板下全部图表定义 |
| `POST /api/bi/charts` | `bi.dashboard.update` | 新增图表 |
| `PUT /api/bi/charts/{id}` | `bi.dashboard.update` | 更新图表配置 |
| `DELETE /api/bi/charts/{id}` | `bi.dashboard.update` | 删除图表 |
| `POST /api/bi/charts/data` | `bi.dashboard.read` | 按 `datasetId` + `queryConfig` + `filters` + `linkageFilters` + `drillPath` 查询聚合数据 |
| `POST /api/bi/charts/field-values` | `bi.dashboard.read` | 查询数据集指定字段去重候选值 |

---

## 5. 前端图表引擎与仪表板设计器（遵循 `AGENTS.md`）

### 5.1 文件清单（`frontend/src/bi/`）
- `bi-dashboard-api.js`：封装 `/api/bi/dashboards/**` 与 `/api/bi/charts/**`。
- `bi-chart-model.js`：14 种图表元信息、ECharts 6 Option 构建器、`@antv/s2` 明细/透视表配置构建器、KPI 格式化、过滤/联动/下钻合并纯函数。
- `BiChartRenderer.vue`：统一视图渲染组件（ECharts 6 + `ResizeObserver`、KPI 卡片、`@antv/s2` `TableSheet`/`PivotSheet`、下钻面包屑、联动清除、跳转按钮）。
- `BiChartDesigner.vue`：三栏拖拽式图表设计器（左：数据集与维度/指标字段拖拽或点击添加；中：实时渲染预览；右：「数据」与「样式」页签）。
- `BiFilterWidget.vue`：过滤组件（文本、下拉单/多选、数值区间、日期区间）。
- `BiDashboardEditor.vue`：基于 `grid-layout-plus` 的 12 列网格画布设计器（新增图表/过滤/文本组件、联动关系配置弹窗、画布主题与背景设置、预览、保存与发布）。
- `BiDashboards.vue`：主工作台（严格遵循 `AGENTS.md`：左侧 260px 全高目录树 `min-height: 0` 内部滚动、窄屏有界高度；右侧浏览与交互态；新增主按钮统一「新增」；所有删除确认统一使用 `ElMessageBox.confirm` warning 弹框）。

### 5.2 支持的 14 种视图类型
1. `BAR`（柱状图） 2. `STACKED_BAR`（堆叠柱状图） 3. `HORIZONTAL_BAR`（条形图） 4. `LINE`（折线图） 5. `AREA`（面积图） 6. `PIE`（饼图） 7. `DONUT`（环形图） 8. `SCATTER`（散点图） 9. `RADAR`（雷达图） 10. `FUNNEL`（漏斗图） 11. `GAUGE`（仪表盘） 12. `DUAL_AXIS`（双轴组合图） 13. `KPI`（指标卡） 14. `TABLE`（明细表，`@antv/s2` `TableSheet`）& `PIVOT`（多维透视表，`@antv/s2` `PivotSheet`）—— 共 15 种图表类型标识（12 种 ECharts + KPI + 明细表 + 透视表）。

---

## 6. 测试与验收标准
- **后端**：`BiChartSqlBuilderTest`、`BiChartQueryEngineTest`（双 H2 内存库验证单源聚合与 Calcite 跨库聚合、下钻、联动、候选值）、`BiDashboardStoreTest`、`BiDashboardControllerTest`（RBAC 403、CRUD、发布/撤回、被图表引用的数据集删除保护 `409`、审计日志）及 `OrganizationNavigationTest` 全部通过。
- **前端**：`frontend/tests/bi-dashboard.test.js` 单测通过，`npm --prefix frontend run build` 零报错。
