# 「BI报表」阶段二：图表引擎与仪表板（Dashboard）Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在「BI报表」菜单下新增「仪表板」二级页面，交付 DataEase 同款拖拽式图表设计器（15 种视图：12 种 ECharts 6 图表 + KPI 指标卡 + `@antv/s2` 明细/透视表）、`grid-layout-plus` 响应式网格画布、过滤组件、图表联动、层级下钻、跳转与发布控制，后端复用阶段一数据集编译与 Apache Calcite 联邦查询引擎。

**Architecture:** 后端在 `com.example.governance.bi` 下新增 `chart` 与 `dashboard` 子包：`BiChartSqlBuilder` 将数据集 SQL 包装为内层子查询并动态编译聚合/分组/多条件过滤/下钻/排序，`BiChartQueryEngine` 路由到原库直推或 Calcite 跨源联邦执行；`BiDashboardGroupStore`/`BiDashboardStore`/`BiChartStore` 管理目录树、仪表板与图表持久化。前端引入 MIT 协议的 `grid-layout-plus` 与 `@antv/s2`，复用内置 ECharts 6，构建 `BiChartRenderer.vue`、`BiChartDesigner.vue`、`BiFilterWidget.vue`、`BiDashboardEditor.vue` 与 `BiDashboards.vue` 并挂载到 `App.vue`。

**Tech Stack:** Java 17, Spring Boot 3.5.8, Flyway (PostgreSQL/H2 & MySQL 8), Apache Calcite 1.42.0, Vue 3.5, Element Plus 2.14.8, ECharts 6.0.0, `@antv/s2` (MIT), `grid-layout-plus` (MIT).

---

### Task 1: Flyway V49 双库迁移与权限/审计/导航注册

**Files:**
- Create: `backend/src/main/resources/db/migration/V49__bi_dashboards.sql`
- Create: `backend/src/main/resources/db/mysql/V49__bi_dashboards.sql`
- Modify: `backend/src/main/java/com/example/governance/security/PermissionCatalog.java`
- Modify: `backend/src/main/java/com/example/governance/security/AuditCatalog.java`
- Modify: `backend/src/test/java/com/example/governance/organization/OrganizationNavigationTest.java`
- Modify: `backend/src/test/java/com/example/governance/bi/BiInfrastructureTest.java`

- [ ] **Step 1**: 创建 `V49__bi_dashboards.sql`（H2/PG 与 MySQL 8 双版本）：包含 `bi_dashboard_groups`、`bi_dashboards`、`bi_charts`（`dataset_id` 外键引用 `bi_datasets(id)` 无级联删除）、`permission_catalog`（`bi.dashboard.read/create/update/delete/publish`，`sort_order` 606~610）、`menus`（在 `bi` 下插入 `仪表板` `component='bi/dashboards'`, `sort_order=5`）、`role_permissions` & `role_menus`（授予 `role_id=1`）。
- [ ] **Step 2**: 更新 `PermissionCatalog.java`（新增 `bi.dashboard` 5 项权限、`moduleForComponent` `"bi/dashboards"`、`modulesForComponent("bi")` 包含 `bi.dashboard` 和 `bi.dataset`，以及 `/api/bi/dashboards/**` 与 `/api/bi/charts/**` 全部路由映射）。
- [ ] **Step 3**: 更新 `AuditCatalog.java`（新增 `bi.dashboard.*` / `bi.chart.*` 动作与 `bi_dashboard_folder` / `bi_dashboard` / `bi_chart` 对象类型）。
- [ ] **Step 4**: 更新 `OrganizationNavigationTest.java`（更新全权限根菜单组件数量与包含 `bi/dashboards` 的预期）和 `BiInfrastructureTest.java`（验证 `bi.dashboard.*` 路由与组件映射）。
- [ ] **Step 5**: 运行 `mvn -f backend/pom.xml clean test -Dtest="BiInfrastructureTest,OrganizationNavigationTest,ApplicationTest"` 验证通过并提交 Git。

---

### Task 2: 图表查询模型与动态聚合 SQL 编译器（`BiChartModels`, `BiChartSqlBuilder`）

**Files:**
- Create: `backend/src/main/java/com/example/governance/bi/chart/BiChartModels.java`
- Create: `backend/src/main/java/com/example/governance/bi/chart/BiChartSqlBuilder.java`
- Test: `backend/src/test/java/com/example/governance/bi/chart/BiChartSqlBuilderTest.java`

- [ ] **Step 1**: 定义 `BiChartModels` 全部领域 Record（`DimensionField`, `MeasureField`, `FilterCondition`, `SortRule`, `DrillStep`, `ChartQueryConfig`, `ChartDataRequest`, `ChartDataColumn`, `ChartDataResult`, `FieldValuesRequest`, `TreeNode`, `ChartDetail`, `SaveChartRequest`, `DashboardDetail`, `SaveDashboardRequest`）。
- [ ] **Step 2**: 实现 `BiChartSqlBuilder`：
  - 将数据集编译 SQL 包装为 `FROM (<dataset_sql>) _bi_ds`。
  - 校验所有维度、指标、系列、过滤、排序、下钻字段均在数据集 `checked=true` 的输出字段白名单内。
  - 实现下钻层级解析（`drillPath` 作为上层等值条件，当前聚焦维度下移至 `drillFields[drillPath.size()]`）。
  - 实现聚合函数（`SUM`, `AVG`, `COUNT`, `COUNT_DISTINCT`, `MIN`, `MAX`）、时间粒度格式化（`RAW`, `YEAR`, `MONTH`, `DAY`）、全操作符过滤（含 `IN`/`NOT_IN`/`BETWEEN`/`LIKE`/`IS_NULL`/`IS_NOT_NULL` 及 MySQL 反斜杠转义）、排序及 `limit`（默认 1000，上限 5000），以及 `buildFieldValuesSql`。
- [ ] **Step 3**: 编写 `BiChartSqlBuilderTest.java`（覆盖聚合、下钻、联动过滤、字段白名单防注入、MySQL 字面量转义、候选值 SQL），运行 `mvn -f backend/pom.xml test -Dtest=BiChartSqlBuilderTest` 通过并提交。

---

### Task 3: 图表聚合与候选值执行引擎（`BiChartQueryEngine`）

**Files:**
- Create: `backend/src/main/java/com/example/governance/bi/chart/BiChartQueryEngine.java`
- Test: `backend/src/test/java/com/example/governance/bi/chart/BiChartQueryEngineTest.java`

- [ ] **Step 1**: 实现 `BiChartQueryEngine`：加载数据集详情并复用 `BiQueryEngine.DataSourceLookup`、`BiDatasetSqlBuilder` 与 Calcite `JdbcSchema` + `BI_SQL` 物化表能力执行 `queryChartData` 与 `queryFieldValues`，统一 30s 超时（`BiQueryTimeoutException`）与错误脱敏。
- [ ] **Step 2**: 编写双 H2 内存库集成测试 `BiChartQueryEngineTest.java`（验证单源聚合、Calcite 跨库聚合、下钻 + 联动过滤、`queryFieldValues`），运行 `mvn -f backend/pom.xml test -Dtest=BiChartQueryEngineTest` 通过并提交。

---

### Task 4: 仪表板与图表持久化存储层（`BiDashboardGroupStore`, `BiDashboardStore`, `BiChartStore`, `BiConfiguration`）

**Files:**
- Create: `backend/src/main/java/com/example/governance/bi/dashboard/BiDashboardGroupStore.java`
- Create: `backend/src/main/java/com/example/governance/bi/dashboard/BiDashboardStore.java`
- Create: `backend/src/main/java/com/example/governance/bi/chart/BiChartStore.java`
- Modify: `backend/src/main/java/com/example/governance/bi/BiConfiguration.java`
- Test: `backend/src/test/java/com/example/governance/bi/dashboard/BiDashboardStoreTest.java`

- [ ] **Step 1**: 实现 `BiDashboardGroupStore`（目录树查询、文件夹增删改、同级重名抛 `IllegalStateException`、防环、非空删除抛 `IllegalStateException`）。
- [ ] **Step 2**: 实现 `BiDashboardStore`（仪表板创建、读取、更新、删除、发布/撤回、`canvas_style_json` 与 `layout_json` 持久化）。
- [ ] **Step 3**: 实现 `BiChartStore`（按仪表板查图表、图表创建/更新/删除、单个查询）。
- [ ] **Step 4**: 在 `BiConfiguration` 注册上述 4 个 Bean（含 `BiChartQueryEngine`），编写 `BiDashboardStoreTest.java` 验证并通过后提交。

---

### Task 5: 仪表板与图表 REST 控制器（`BiDashboardController`, `BiChartController`）

**Files:**
- Create: `backend/src/main/java/com/example/governance/bi/dashboard/BiDashboardController.java`
- Create: `backend/src/main/java/com/example/governance/bi/chart/BiChartController.java`
- Test: `backend/src/test/java/com/example/governance/bi/dashboard/BiDashboardControllerTest.java`

- [ ] **Step 1**: 实现 `BiDashboardController`（`/api/bi/dashboards/**` 全部 10 个端点，接入 `AuditLog`、400/403/404/409 状态映射）。
- [ ] **Step 2**: 实现 `BiChartController`（`/api/bi/charts/**` 全部 6 个端点，含 `POST /data` 与 `POST /field-values`，映射 `BiQueryTimeoutException -> 504`、`IllegalStateException -> 502`、`IllegalArgumentException -> 400`）。
- [ ] **Step 3**: 编写 MockMvc 集成测试 `BiDashboardControllerTest.java`（覆盖 RBAC 403、目录/仪表板/图表 CRUD、发布/撤回、实时出数与候选值、**删除被图表引用的数据集返回 409**、审计日志落库），运行 `mvn -f backend/pom.xml test -Dtest="Bi*Test"` 全部通过并提交。

---

### Task 6: 前端依赖安装、图标、仪表板 API 与图表模型（`bi-dashboard-api.js`, `bi-chart-model.js`）

**Files:**
- Modify: `frontend/package.json` / `frontend/package-lock.json`
- Modify: `frontend/src/menu-icons.js`
- Create: `frontend/src/bi/bi-dashboard-api.js`
- Create: `frontend/src/bi/bi-chart-model.js`
- Create: `frontend/tests/bi-dashboard.test.js`

- [ ] **Step 1**: 在 `frontend` 目录安装 `grid-layout-plus` 和 `@antv/s2`。
- [ ] **Step 2**: 更新 `frontend/src/menu-icons.js` 新增 `biDashboard` 图标（标签 `仪表板`）。
- [ ] **Step 3**: 实现 `frontend/src/bi/bi-dashboard-api.js`（封装 16 个 `/api/bi/dashboards/**` 与 `/api/bi/charts/**` 接口）。
- [ ] **Step 4**: 实现 `frontend/src/bi/bi-chart-model.js`（15 种图表类型元数据、ECharts 6 Option 构建器、`@antv/s2` 明细/透视表配置构建器、KPI 数值格式化、过滤/联动/下钻合并工具、默认画布样式与布局工厂）。
- [ ] **Step 5**: 编写 `frontend/tests/bi-dashboard.test.js` 并运行 `node --test frontend/tests/bi-dashboard.test.js` 验证通过后提交。

---

### Task 7: 前端统一图表与 S2 渲染器（`BiChartRenderer.vue`）

**Files:**
- Create: `frontend/src/bi/BiChartRenderer.vue`

- [ ] **Step 1**: 实现 `BiChartRenderer.vue`：
  - 内部封装请求防竞态加载与错误/空态展示。
  - 按 `chart.chartType` 渲染 ECharts 6（含 `ResizeObserver` 自适应、`click` 事件触发下钻或联动）、KPI 指标卡、`@antv/s2` `TableSheet`（明细表）与 `PivotSheet`（多维透视表，含点击行/单元格触发联动）。
  - 顶部栏显示标题、下钻面包屑（可点击逐级回退）、联动激活状态与一键清除按钮、外部/内部跳转图标、手动刷新按钮。
- [ ] **Step 2**: 验证 `vue/compiler-sfc` 编译通过并提交。

---

### Task 8: 前端拖拽式图表设计器（`BiChartDesigner.vue`）

**Files:**
- Create: `frontend/src/bi/BiChartDesigner.vue`

- [ ] **Step 1**: 实现三栏式图表设计器（支持弹窗或全屏抽屉模式）：
  - **左栏**：选择 BI 数据集（自动拉取字段，按维度/指标分组展示，支持搜索、HTML5 拖拽与点击快捷添加）。
  - **中栏**：实时渲染 `BiChartRenderer`，展示查询耗时、执行模式（`单源直推` / `Calcite 联邦`）与行数。
  - **右栏**：「数据」页签（15 种图表类型宫格选择、维度/系列/指标/过滤/排序/下钻维度槽位、支持拖拽放入、聚合函数/日期粒度/排序/过滤操作符配置）与「样式」页签（标题、配色方案、图例位置、标签显隐、坐标轴、KPI 前后缀、S2 行高/总计开关、跳转配置）。
- [ ] **Step 2**: 验证构建并提交。

---

### Task 9: 前端过滤组件与网格仪表板编辑器（`BiFilterWidget.vue`, `BiDashboardEditor.vue`）

**Files:**
- Create: `frontend/src/bi/BiFilterWidget.vue`
- Create: `frontend/src/bi/BiDashboardEditor.vue`

- [ ] **Step 1**: 实现 `BiFilterWidget.vue`：支持文本输入（`LIKE`）、下拉单/多选（`IN`/`EQ`，自动从 `/api/bi/charts/field-values` 加载去重选项）、数值区间与日期区间（`BETWEEN`），支持一键重置并向绑定目标图表分发过滤条件。
- [ ] **Step 2**: 实现 `BiDashboardEditor.vue`：基于 `grid-layout-plus` 12 列网格画布，支持新增图表（调起 `BiChartDesigner`）、新增过滤组件（配置数据集/字段/控件类型/作用图表）、新增富文本/标题卡片、配置图表联动关系弹框、配置主题（浅色/深色）与背景色、预览切换、保存草稿与发布；移除组件严格使用 `ElMessageBox.confirm(..., { type: 'warning' })`。
- [ ] **Step 3**: 验证构建并提交。

---

### Task 10: 前端仪表板主工作台（`BiDashboards.vue`）、`App.vue` 集成与全栈验收

**Files:**
- Create: `frontend/src/bi/BiDashboards.vue`
- Modify: `frontend/src/App.vue`

- [ ] **Step 1**: 实现 `BiDashboards.vue`：严格遵循 `AGENTS.md`（左侧 260px 全高目录树 `min-height: 0` 内部滚动、窄屏有界高度；工具栏与主新增按钮统一使用「新增」文案；所有文件夹/仪表板删除使用 `ElMessageBox.confirm` warning 弹框；右侧浏览态支持全局过滤、图表联动、下钻、跳转、全屏展示、发布/撤回/编辑/删除）。
- [ ] **Step 2**: 修改 `frontend/src/App.vue`：导入 `BiDashboards.vue`，当 `section === 'bi'` 时按 `groupPages.bi === 'datasets'` 渲染 `BiDatasets`，否则（`'dashboards'` 或默认）渲染 `BiDashboards`。
- [ ] **Step 3**: 全栈最终验证：
  - `node --test frontend/tests/bi-dataset.test.js frontend/tests/bi-dashboard.test.js`
  - `npm --prefix frontend run build`
  - `mvn -f backend/pom.xml test -Dtest="Bi*Test,OrganizationNavigationTest,DataSourceDeletionApiTest,ApplicationTest"`
- [ ] **Step 4**: 提交并标记全部步骤完成。
