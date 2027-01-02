# 数据血缘独立模块设计（方案 A · 血缘画布）

> 配套可交互原型：`.superpowers/brainstorm/69575-1798863817/content/lineage-canvas-prototype.html`（本地设计稿，不随仓库提交）。
> 原型已按 1440×900 / 1180×800 验证默认视图、字段高亮、任务高亮、表级视图、范围切换、空状态、缩放与搜索。

## 意图与为什么

字段血缘此前做成了「数据对象页/处理任务页里的一个弹框，手工声明字段到字段的连线」。这个形态有两个根本问题：血缘是**配置出来的**，不是**推导出来的**；而且它依附在别的页面上，用户无法从一个入口看"数据是怎么流转的"。

现在底层已经改成任务驱动：发布任务时解析 ORCH 定义（来源表、字段映射、计算/清洗/脱敏步骤、去向表），把结果写入 `task_field_lineage`。血缘因此天然是任务定义的投影，重新发布即自动更新，不存在也不允许手工编辑。

剩下的问题是**呈现**：需要把它做成数据治理产品里一个标准的、只读的独立模块——用户选一个数据对象，就能以它为中心看到上下一层层的数据流转，能落到字段级看"这个字段从哪来、被什么任务怎么加工过、又流到哪去"。

## 目标

- 新增独立页面「数据资产 → 数据血缘」，从已发布的处理任务自动解析出血缘，页面只读，无任何新增/编辑/删除入口。
- 以数据对象为中心展开**表级**与**字段级**两种视图，支持 1 层 / 2 层 / 全部 三种查看范围。
- 字段级可追踪：选中字段后高亮其完整上下游链路，右侧给出每个来源/去向的**任务、版本、转换类型、处理过程**。
- 展示"未解析"：任务里复杂 SQL 或脚本写入只能解析到表级时，用明确标记说明，不伪造字段连线。
- 空状态可解释：对象没有血缘时说明原因并把用户引向处理任务，而不是给一片空白。
- 与现有产品语言一致：沿用外壳、`tokens.css`、Element Plus 组件与项目界面规范。

## 非目标（anti-goals）

- 不做手工血缘编辑（不提供新增/修改/删除连线，不提供"血缘标注"）。
- 不做血缘影响分析/变更预警（二期考虑：字段删除前的下游影响面清单）。
- 不解析 BI 数据集 SQL、数据服务 SQL 的血缘（它们不是 ORCH 任务定义，二期接入）。
- 不做数据质量、指标口径溯源（属其他模块）。
- 不做血缘导出、截图分享、定时订阅（后续按需）。

## 现状与约束

**数据来源**：`task_field_lineage`，每个任务每次发布整体替换，字段为
`task_id, task_version, source_source_id, source_schema, source_table, source_field, target_source_id, target_schema, target_table, target_field, transform_kind, detail, resolved`。

**转换类型**（`transform_kind`）：`DIRECT` 直通、`RENAME` 重命名、`CAST` 类型转换、`CALC` 计算、`CLEAN` 清洗、`MASK` 脱敏、`UNRESOLVED` 未解析。

**只覆盖已发布任务**：草稿中的改动不产生血缘；任务被删除时其血缘同时清除。历史版本不保留（只保留当前版本）。

**对象登记不是前提**：血缘边按 `(source_id, schema, table)` 记录，可能指向未在「数据对象」登记的表。这类节点必须能显示（表名 + 未登记标记），只是没有字段清单与对象详情。

**字段名大小写**：匹配一律 `LOWER(...)`，展示用登记的原名；未登记表用边里记录的原始字段名。

**规模上限**：血缘边可能很多（宽表 + 多层），图查询必须设上限并有截断提示，不能一次拉全库。

**技术栈约束**：Vue 3 单文件组件 + Element Plus，无前端路由（`App.vue` 按 `section`/`groupPages` 渲染）。画布复用编排器已在用的 `@vue-flow/core`（`OrchestratorEditor.vue` / `OrchNode.vue` / `OrchFlowEdge.vue` 已经用它实现了「字段逐行 + 每行 Handle 端口 + 自定义边 + 边标签」），血缘画布与它同构，见下节。

### 画布技术选型：复用 `@vue-flow/core`

选型理由（对照现有代码，不是凭假设）：曾考虑「自行绘制 DOM 节点 + SVG 边」，理由是字段级端口定制成本高；核对后发现编排器已经把这件事做过一遍，自绘反而是重复劳动且要自己实现缩放、平移、视口裁剪与标签避让。逐项对比如下：

| 需要的能力 | `@vue-flow/core` 现状 | 自绘的代价 |
| --- | --- | --- |
| 每个字段一行、行尾一个端口 | `OrchNode.vue` 已用 `<Handle :id="p.id" :position="Position.Right">` 逐行渲染（`port-row` + `port-handle`） | 端口坐标、命中区、连线锚点全要自己算 |
| 线上挂「任务名 v版本」标签 | `OrchFlowEdge.vue` 已用 `getSmoothStepPath` + `EdgeLabelRenderer` | 标签避让、缩放跟随要自己处理 |
| 缩放 / 平移 / 适应 / 拖拽 | `<VueFlow>` 内建 `fitView`、`min/max-zoom`、`Background` | 已实现过一遍的交互重写一次 |
| 多端口连多端口（一条字段边一条线） | `sourceHandle/targetHandle` 原生支持 | 并行边错开要自己算贝塞尔参数 |
| 大量节点性能 | 视口裁剪由库处理 | 需要自己做可见性裁剪 |

代价只有一条：布局位置要显式给定（vue-flow 不会自动分层）。这正好保留——分层/列分配/堆叠仍由纯函数 `lineage-layout.js` 计算，输出 `nodes[].position` 与 `edges[]`，既可在 node 里单测，也避免把算法绑死在库上。

约定：
- 一个血缘节点 = 一个自定义 node 类型 `lineageNode`（表头 + 字段行 + Handle）；字段级与表级共用同一组件，表级隐藏字段行。
- 一条字段边 = 一个自定义 edge 类型 `lineageEdge`（按 `kind` 取色、未解析虚线、标签在 `EdgeLabelRenderer`）。
- 表级视图的「同来源表→同目的表→同任务」聚合仍在数据层完成（后端已聚合），前端不做二次合并。
- 折叠/展开一跳用 vue-flow 的 `hidden` 标记节点，不重建整图。
- 不使用 `MiniMap`（血缘图节点少、加小地图反而干扰），保留 `Background` 点阵。

## 方案对比

| 方案 | 形态 | 取舍 |
| --- | --- | --- |
| **A 血缘画布（已选）** | 左侧定位对象，中间以表为节点、任务为连线的图，右侧血缘详情；表级/字段级切换 | 最直观地表达"流转"；代价是需要图查询接口 + 画布 + 布局算法 |
| B 清单 + 图谱预览 | 先看对象清单（上游数/下游数/关联任务），点行看缩略图，再打开图谱 | 便于盘点覆盖与缺口；看具体链路多一步，仍要画布 |
| C 字段链路表 | 表格逐行列出字段级链路、转换、任务 | 实现最轻、信息密度高；缺少全局流向，回答不了"这张表上下游长什么样" |

选 A。血缘模块的核心价值是让人一眼看懂数据怎么流，而不是查询明细；明细以右侧详情和任务视图承担，正好补上 A 的信息密度短板。

## 行业通行做法（设计依据）

血缘产品的界面分工在主流产品里高度一致，本设计照此对齐，不另立形态：

| 维度 | 通行做法 | 代表产品 | 本设计的对应 |
| --- | --- | --- | --- |
| 详情页默认深度 | **默认 1 跳**（一级上游 + 一级下游），不是全链路 | DataWorks「默认以当前表为中心，展开其一级上游和一级下游」；DataHub「默认 1 度，以避免高开销查询」；Atlas 默认 `depth=1`；OpenMetadata 由 Upstream/Downstream Depth 决定 | 画布「范围」默认 `1 层` |
| 全链路怎么给 | 显式选择深度（1/2/3+ 或 Up to N / All），不默认渲染 | DataHub 1/2/3+（3+ 即不限）；OpenMetadata Depth 设置；Informatica「All hops / Up to N」 | 「范围」提供 `1 层 / 2 层 / 全部` |
| 大图怎么控 | 每层节点分页或上限，超出提示 | OpenMetadata `Nodes Per Layer` + `Load more (73 more)`；Atlas 超过约 50 节点卡顿 | 节点 60 / 边 800 上限 + 截断提示 |
| 字段级怎么呈现 | **叠加在表级画布上**：展开表显示字段，选中某字段高亮其路径子图；不把每张表的每个字段都当节点铺满 | DataHub「不能把所有列都画成节点」；OpenMetadata `Layers → Column`；Purview 选节点后列字段 | 字段级视图保留表节点、字段行内嵌，选中字段做链路高亮 |
| 字段的多跳 | 选定单字段后按层展开 / 高亮路径；**另有「以单列为中心」的聚焦视图**回答"这个字段最终来自哪" | DataHub 列面包屑切单列聚焦视图；DataWorks 字段血缘切字段逐层展开 | 画布高亮 + 详情的「直接 / 全部」两档（见下） |
| 可达集合（影响分析） | **用清单，不用图**：可切上/下游、选层级、按类型/Owner 筛选、每行带 `Node Depth`、可导出 | OpenMetadata Impact Analysis（Asset Level / Column Level）；DataHub Impact Analysis（默认 1 度、导出上限 1 万行）；DataWorks 影响分析（最多 50 层，可下载/邮件通知） | 一期由详情「全部」档承担；完整的影响分析（筛选 + 导出）列二期 |
| 图与清单的关系 | 图负责"看形状"，清单负责"要全量、要导出" | OpenMetadata 明确：图上搜索只覆盖已加载节点，**要完整清单请用 Impact Analysis** | 详情「全部」档明确标注截断与上限，不假装全量 |

结论（回答"企业级是不是一路到底列全链"）：**不是默认全链**。企业级的通行形态是「图默认一跳 + 按需加深」，而"一路到底"的需求由**另一条路径**满足——字段聚焦的全链路（DataHub 的单列聚焦视图）和影响分析清单（带层级、可筛选导出）。本设计把这两条都保留：画布按跳数展开，详情用「直接 / 全部」两档承接全链路追源。


## 信息架构

- 一级入口：`数据资产`（menu id=2）→ 新增二级菜单 `数据血缘`，`component = assets/lineage`，`route_path = /assets/lineage`，`icon = lineage`（新增图标），`sort_order = 55`（数据对象 50 之后、主数据 60 之前）。
- 页面标题：「数据血缘」+「只读」标记 + 副标题「由已发布的处理任务自动解析，任务重新发布后自动更新」。
- 页面结构：三栏全高工作区，占满内容区高度，左右两栏固定宽度、中间自适应；分页不适用（无列表分页）。

```
┌──────────────────────────────────────────────────────────────────────┐
│ 数据血缘 [只读] 由已发布任务自动解析…      视图[表级|字段级] 范围[1|2|全部] ⟳ │
├────────────┬──────────────────────────────────────────┬──────────────┤
│ 定位数据对象 │            血缘画布                       │   血缘详情    │
│ 搜索        │   ┌──────┐   任务    ┌──────┐            │  对象概览     │
│ 已接入 5    │   │ 表 A │ ────────▶ │ 表 B │            │  关联任务     │
│ 未接入 2    │   └──────┘            └──────┘            │  字段来源     │
│            │        中心对象标记 / 图例 / 缩放           │  任务转换     │
└────────────┴──────────────────────────────────────────┴──────────────┘
```

## 交互设计

### 1. 左侧：定位数据对象

- 标题「定位数据对象」+ 总数；下方搜索框（对象中文名或表名，即时过滤，不区分大小写）。
- 分组：「已接入血缘」在前、「未接入血缘」在后，各组带数量。
- 每行：对象中文名（单行省略）+ 右侧 `↑上游数 ↓下游数`；第二行等宽字体表名。未接入对象显示灰色「未接入」标签。
- 当前中心对象高亮（`--color-primary-soft` 底 + 左侧 2px 主色条）。
- 点击行即把该对象设为视图中心（等价于"以它为中心重新展开"）；搜索无结果时显示「未找到匹配的数据对象」。
- 面板底部固定说明：「血缘由已发布处理任务自动解析，随任务版本自动更新，不支持手工编辑。」

### 2. 中间：血缘画布

**节点（= 数据对象）**

- 头部：表格图标 + 中文名 + 数据源名（字段级）；表级视图下只留中文名以省宽度。第二行等宽表名。
- 字段级节点体：字段行，每行「字段名 + 类型 + PK 标记」；有血缘接入的字段行右侧带端口圆点（连线锚点）。
- 字段级底部留 6px 空白；表级节点底部为两行统计：`N 个字段 · 关联任务 M` / `上游 x · 下游 y · 数据源`。
- 未登记表节点：头部加「未登记」灰标，节点体只列血缘边里出现过的字段，不提供对象跳转。
- 中心对象：主色描边 + 左上「中心对象」标签（画布左上角常驻 chip 也显示中心对象中文名与表名）。

**连线（= 任务的字段映射）**

- 字段级：从来源字段端口到目的字段端口的三次贝塞尔曲线；同源同目标的并行边沿曲线参数错开，避免完全重叠。
- 颜色按转换类型：直通灰蓝、重命名蓝、类型转换紫、计算青、清洗绿、脱敏琥珀、未解析橙（虚线）。
- 跨列（跳过一层以上）的边绕到画布下方，避免穿过节点。
- 悬停连线：加粗 + 显示浮层标签「转换类型 · 字段：来源 → 目的 · 任务名 v版本」，点击可打开任务视图。
- 表级：同一「来源表 → 目的表」的多条字段边合并为一条任务连线，标签「任务名 v版本」；同一对表有多个任务时按任务 id 排序并上下错开标签；未解析边为橙色虚线。

**顶部工具条**

- `视图`：表级 / 字段级（默认字段级）。切换保留中心对象与范围；字段级下若当前选中的字段在新视图不存在则回到对象视图。
- `范围`：1 层 / 2 层 / 全部（默认 1 层）。语义为**无向跳数**：从中心对象出发，无论上游下游，最多 N 跳的对象都进入画布。
- `刷新`：图标按钮，重新拉取图数据；刷新中禁用并转圈。
- 切换视图/范围时画布重新布局并重置缩放为「适应」。

**画布操作**

- 拖拽空白处平移；`−` / `+` 以画布中心缩放（0.4×–2.5×）；`适应` 回到恰好铺满；`Ctrl/⌘ + 滚轮`缩放。
- 左下角图例：字段级按**当前图中实际出现**的转换类型动态生成；表级显示「任务（名称 · 版本）」与「未解析（仅表级）」。
- 点击空白处或按 `Escape` 从字段/任务视图退回对象视图（不改变中心对象）。

**选中与高亮**

- 点字段行：右侧进入字段视图；画布上沿可见边做 BFS，把该字段的完整上下游链路（含多跳）高亮，其余节点/字段/连线淡化；链路中的连线显示转换标签。
- 点节点头部：右侧进入该对象概览；只保留与该节点相关的连线，其余淡化；节点高亮描边。
- 双击节点：把该节点设为视图中心。
- 点任务标签或详情里的任务项：高亮该任务的全部连线及其涉及的字段，其余淡化；右侧进入任务视图。
- 淡化方式：不透明度降到 0.28–0.35，不做位移，避免布局跳动。

**空状态**

- 中心对象无任何血缘边时，画布区域显示空状态：图标 + 「「对象名」暂无血缘数据」+ 说明（包含该表的处理任务发布后会自动生成……）+ 「前往处理任务」主按钮 + 「刷新」文字按钮 + 底部元信息（表名 · 数据源 · 模式 · 字段数）。
- 数据被截断时（节点数或边数达上限）在画布右上角显示常驻提示条「仅显示前 N 个关联对象，请缩小范围或切换到表级」。

### 3. 右侧：血缘详情（只读）

三种视图，共用 `返回` 按钮 + 顶部小标题（血缘详情 / 字段血缘 / 任务血缘）。

**对象概览**（默认）

- 对象卡片：图标 + 中文名 + 表名；下方 chips：数据源、模式、类型（`object_type`）。
- 四项统计：上游对象数 / 下游对象数 / 上游字段数 / 下游字段数。
- 若该对象不是中心对象，显示「设为视图中心」按钮。
- 表级视图下若有任务，显示文字按钮「切换到字段级，查看字段来源与转换 →」。
- 「关联任务」列表：每条任务显示 任务名 + `v版本`、关系说明（`写入本表 · N 个字段` / `读取本表 · N 个字段` / `读取并写入本表 · N 个字段` / `表级记录（未解析）`）、转换类型分布小标签（如「重命名 2」「脱敏 1」）；点击进入任务视图。
- 底部说明：血缘由已发布任务自动解析生成……

**字段血缘**

- 头部：字段名（等宽、加粗）+ 类型 + PK 标记；下一行「对象中文名 · 表名」。
- 「上游来源」「下游去向」两块，各带数量。**列表按「直接 / 全部」两档展示**（默认直接）：
  - `直接`：只列一跳（当前字段的直接上游/下游）。
  - `全部`：列到链路尽头，每行带 **层级（第几跳）**，并按层级分组（第 1 跳、第 2 跳…），链路走到尽头或遇到未解析即止。
  - 这一档的意义是回答「这个字段最终来自哪张源表的哪个字段」——一跳只回答「上一层是谁」。两档都是同一次查询的结果（后端一次算好可达集合），切换不重新请求。
- 每行卡片：对端字段名（等宽）、转换类型标签、层级徽标（`第 2 跳`）、对端表名 + 对象名、任务名 + 版本（可点）、处理过程文本（`detail`）。
- 层级超过 5 跳的默认折叠为「展开剩余 N 个」；单方向超过 200 行时提示「仅显示前 200 条，完整清单请用影响分析」（二期能力，一期给出可读上限提示）。
- 无上下游时显示「无上游来源」/「无下游去向」空块。
- 该对象存在未解析写入时，面板底部显示警告块：「该对象存在未解析的 SQL 写入，部分字段级来源尚未识别，仅记录到表级。」
- 底部说明：链路按字段级血缘自动串联；点击任务可查看该任务的全部转换与处理过程。

**任务血缘**

- 头部：任务名 + `v版本`；副标题「任务 #id · N 个来源对象 → M 个目的对象」。
- 未解析时警告块：「该任务使用复杂 SQL 或脚本写入，字段映射未能完全解析，血缘仅记录到表级。」
- 「转换字段」分组：按 `来源表 → 目的表` 成对分组，组头是两张表 chip + 箭头；组内逐条列出 `转换类型标签 + 来源字段 → 目的字段`，下一行显示处理过程 `detail`。未解析行显示「表级记录（字段未解析）」。
- 底部：说明 + 按钮「在处理任务中查看」（跳转处理任务并选中该任务）。

### 4. 状态、反馈与可访问性

| 状态 | 表现 |
| --- | --- |
| 首次加载 | 画布骨架（灰块占位）+ 详情面板骨架；左侧列表骨架行 |
| 刷新中 | 刷新按钮转圈、画布保持内容不清空 |
| 加载失败 | 画布区错误块「血缘数据读取失败」+ 错误原因 + 「重试」；左侧列表与详情显示空 |
| 无权限 | 页面整体替换为「当前账号没有查看数据血缘的权限」提示（接口 403） |
| 截断 | 画布右上常驻提示条 |
| 对象已删除/无血缘 | 空状态块 |

- 所有可点元素使用 `<button>`；分段控件用 `aria-pressed`；图标按钮带 `aria-label` 与 `title`。
- 画布节点/字段行可 `Tab` 聚焦，`Enter` 触发选中；焦点环使用主色 2px 外描边。
- 颜色不作为唯一信息载体：转换类型始终有文字标签，未解析始终有「未解析」字样。
- 动效：视图切换时节点淡入（≤180ms），悬停/高亮即时，不做持续动画；`prefers-reduced-motion` 下关闭淡入。

### 5. 响应式

- ≥1440：三栏（左 240 / 中自适应 / 右 320）。
- 1200–1439：侧边栏收起（现有外壳行为），顶栏显示品牌标识；三栏保留，右栏收窄到 300。
- 900–1199：右栏改为可叠加抽屉（点击字段/节点时从右侧滑出），画布占满；左栏收窄到 200。
- <900：左栏折叠为顶部下拉选择器（当前中心对象），画布全宽，详情为底部抽屉；画布允许横向滚动而不压缩节点。

### 6. 视觉规范

- 全部颜色取 `tokens.css` 变量，不新增裸色值；转换类型色板以 CSS 变量落在 `tokens.css`：

| 转换 | 语义 | 建议变量 | 值（与现有色板同族） |
| --- | --- | --- | --- |
| DIRECT | 直通 | `--lineage-direct` | `#A3B3C9` |
| RENAME | 重命名 | `--lineage-rename` | `#4A8FF5` |
| CAST | 类型转换 | `--lineage-cast` | `#8B6FE8` |
| CALC | 计算 | `--lineage-calc` | `#19A0BC` |
| CLEAN | 清洗 | `--lineage-clean` | `#2EA77C` |
| MASK | 脱敏 | `--lineage-mask` | `#DB9835` |
| UNRESOLVED | 未解析 | `--lineage-unresolved` | `#D97706` |

- 字体：正文/控件 `--ui-common-size`，节点标题 12.5px/600，字段名与表名等宽（`--font-mono`）11.5px，说明文字 11.5px `--ui-text-muted`。
- 圆角与阴影沿用 `--radius-lg` 与 `--shadow-card`；节点卡片 1px `--color-border`，选中 1.5px 主色。
- 画布底色 `--color-bg-page`，节点白底；网格点用 `radial-gradient` 淡点（可选，透明度 ≤0.5）。

## 数据与接口设计

### 数据来源

沿用 `task_field_lineage`（V62 已建），不新增表。读取时做两件事：

1. 把边的 `(source_id, schema, table)` 解析为节点：JOIN `data_objects` 取 `id / display_name / object_type`，JOIN `data_sources` 取数据源名；未登记则节点仅含表名。
2. 字段清单：中心与已登记节点取 `data_object_fields`（按 `ordinal_position`，带 `native_type`、`primary_key_state`）；未登记节点取该节点相关边里出现过的字段名。

> 匹配条件下沉为「`source_id` + `schema` + 表名」，避免同源同名跨模式误匹配；V63 为 `(source_source_id, source_schema, source_table)` 与目标同构各加一条复合索引。V62 的 `(source_id, table_name)` 索引保留不动——两库对 `DROP INDEX` 的语法不兼容（H2 无 `ALTER TABLE … DROP INDEX`），冗余索引在小表上代价可忽略，等后续统一清理。

### 接口（新增，全部挂在 `data.lineage.read` 下）

**1）对象定位列表**

`GET /api/lineage/objects?keyword=&coverage=all|linked|unlinked&limit=300`

```json
[{ "objectId": 2, "name": "E2E 客户表", "table": "e2e_customers", "schema": "",
   "sourceId": 1, "sourceName": "本地 MySQL", "fieldCount": 2,
   "upstreamObjectCount": 1, "downstreamObjectCount": 0, "linked": true }]
```

- 统计按 `distinct 对象` 计算；`linked = upstreamObjectCount + downstreamObjectCount > 0`。
- 排序：已接入在前，按 上游数+下游数 降序，再按 objectId 升序。

**2）血缘图**

`GET /api/lineage/graph?objectId=2&level=field|table&depth=1|2|all&direction=both`

```json
{
  "center": "1:e2e_customers",
  "level": "field",
  "depth": 1,
  "truncated": false,
  "nodes": [
    { "id": "1:e2e_customers", "objectId": 2, "name": "E2E 客户表", "table": "e2e_customers",
      "schema": "", "sourceId": 1, "sourceName": "本地 MySQL", "registered": true, "hops": 0,
      "fields": [{ "name": "id", "type": "INT", "primaryKey": true, "hasLineage": true },
                 { "name": "phone", "type": "VARCHAR(32)", "primaryKey": false, "hasLineage": true }] }
  ],
  "edges": [
    { "id": "5:1:e2e_orders:customer_phone>1:e2e_customers:phone",
      "from": "1:e2e_orders", "fromField": "customer_phone",
      "to": "1:e2e_customers", "toField": "phone",
      "taskId": 5, "taskName": "客户信息同步", "taskVersion": 1,
      "kind": "RENAME", "detail": "字段映射 customer_phone → phone（STRING）", "resolved": true }
  ]
}
```

- 节点 id 统一 `sourceId:schema:table`（小写归一，schema 为空时留空）。
- `hops` 为从中心出发的无向最短跳数，用于前端分层；前端再按边方向计算列位置（上游向左、下游向右、双向节点就近）。
- `level=table` 时 `fields` 省略，`edges` 合并为「同来源表 + 同目的表 + 同任务」一条：`fromField/toField = null`，附 `fieldCount` 与 `kinds: {"RENAME":1,"MASK":2}`；只要组内含未解析边即 `resolved=false`。
- 上限：节点 ≤ 60、边 ≤ 800（表级 300）。超出时按 `hops` 升序截断并置 `truncated=true`。
- 中心对象不存在 → 404；对象存在但无边 → `nodes` 仅含中心、`edges` 为空（前端显示空状态）。

**3）字段上下游**

`GET /api/lineage/objects/{objectId}/fields/{field}?depth=1|all&direction=both`

```json
{ "field": "phone", "type": "VARCHAR(32)", "maxDepth": 3,
  "upstream":  [{ "counterpartField": "customer_phone", "hops": 1,
                  "node": { "id": "1:e2e_orders", "name": "E2E 订单表", "table": "e2e_orders", "schema": "", "sourceId": 1, "sourceName": "本地 MySQL", "objectId": 1, "registered": true },
                  "taskId": 5, "taskName": "客户信息同步", "taskVersion": 1, "kind": "RENAME", "detail": "字段映射 customer_phone → phone（STRING）", "resolved": true }],
  "downstream": [] }
```

- **一次返回可达集合，靠参数控制范围**：`depth=1` 只要一跳（默认），`depth=all` 沿字段级边 BFS 到尽头；每条带 `hops`（从当前字段算的跳数）。两种档位都由同一条 BFS 产生，`depth=1` 只是取 `hops===1` 的子集，避免前端二次请求。
- 字段级 BFS 的边界：遇到未解析边（`source_field/target_field` 为空）不跨越，并在结果里以 `stoppedByUnresolved` 告诉前端「链路在此中断」。
- 上限：单方向 BFS 最多 500 节点 / 8 跳，超出置 `truncated=true`（与图接口口径一致）。
- 字段在该对象不存在 → 404；对象无该字段但血缘里有（结构变更后残留）仍照常返回，前端标注「字段已不在当前结构中」。
- 一期前端默认 `depth=1`，用户点「全部」时用 `depth=all` 重新取一次；一次请求的结果缓存 60s。

**4）任务血缘**

`GET /api/lineage/tasks/{taskId}`

```json
{ "taskId": 5, "taskName": "客户信息同步", "taskVersion": 1,
  "sourceObjectCount": 1, "targetObjectCount": 1,
  "edges": [ { "from": { "table": "e2e_orders", "schema": "", "objectId": 1, "name": "E2E 订单表" },
               "fromField": "customer_phone",
               "to": { "table": "e2e_customers", "schema": "", "objectId": 2, "name": "E2E 客户表" },
               "toField": "phone", "kind": "RENAME", "detail": "…", "resolved": true } ] }
```

- 任务不存在 → 404；任务存在但无血缘（草稿未发布、空定义）→ `edges: []`。

### 权限与菜单（V63 迁移，双库）

- `PermissionCatalog`：新增模块 `data.lineage`（数据血缘），操作 `read`（查看，`data.lineage.read`，描述「查看数据对象与任务的字段级血缘」）；`moduleForComponent("assets/lineage") -> "data.lineage"`；路由：
  - `GET /api/lineage/**` → `data.lineage.read`
- 迁移脚本：插入 `permission_catalog` 一行；授予 role_id=1；插入菜单（`component='assets/lineage'`，`icon='lineage'`，`sort_order=55`，parent_id=2）；菜单插入用 `SELECT COALESCE(MAX(id),0)+1 … FROM menus` 写法，避免与既有 id 冲突。
- `menu-icons.js` 增加 `lineage` 图标（三节点两连线走向）与中文标签「数据血缘」。
- `App.vue`：`assets` 分支增加 `DataLineage`（`groupPages.assets === 'lineage'`）；`AGENT_NAV_MAP` 增加 `lineage` / `data-lineage` → `{ section:'assets', child:'lineage' }`，保证智能体跳转可用。
- 审计：本模块只读，不新增审计事件；若后续加导出再加。

## 前端实现设计

### 组件拆分

```
frontend/src/
  DataLineage.vue                    页面外壳：工具条 + 三栏 + 状态机
  lineage-api.js                     getLineageObjects / getLineageGraph / getFieldLineage / getTaskLineage
  components/lineage/
    LineageRail.vue                  左侧定位列表（搜索、分组、计数）
    LineageCanvas.vue                画布：<VueFlow> + 自定义节点/边 + 缩放控件 + 空状态
    LineageNode.vue                  自定义节点：表头 + 字段行（逐行 Handle），字段级/表级共用
    LineageEdge.vue                  自定义边：按 kind 取色、未解析虚线、EdgeLabelRenderer 标签
    LineageDetail.vue                右侧详情（object / field / task 三视图）
    lineage-kinds.js                 转换类型标签与颜色映射（单一来源）
    lineage-layout.js                纯函数布局：分层、列分配、节点堆叠 → nodes.position / edges
```

### 状态

```js
{ center: null, level: 'field', depth: 1, selection: { type: 'object' },   // | {type:'node',nodeId} | {type:'field',nodeId,field} | {type:'task',taskId}
  graph: null, loading: false, error: '', fieldDetail: null, taskDetail: null, highlight: { edges:Set, fields:Set, nodes:Set } }
```

- `selection` 变化只重算高亮，不重新请求图（字段详情/任务详情按需请求，带 60s 内存缓存）。
- `center`、`level`、`depth` 变化重新请求 `/api/lineage/graph`；请求带序号防抖，旧响应丢弃。

### 布局与画布装配（`lineage-layout.js` + `LineageCanvas.vue`）

1. **列分配**：以中心节点为 0 列；对有向边做松弛迭代（最多 N 轮）得到列号：上游为负、下游为正、中心为 0；仍为 0 但与中心任一侧连通的节点按边方向放到 ±1，避免堆在中心列。
2. **列内排序**：按「与相邻列已定位节点的重心」排序减少交叉；中心列中心对象置顶。
3. **坐标**：同列节点纵向堆叠居中，节点间 30px 垂直间距；列间距字段级 260px、表级 210px（vue-flow 的节点宽高由节点内容决定，列距按「节点宽 + 通道宽」给足，表级节点窄所以列距可小）。
4. **交给 vue-flow**：布局函数输出 `[{ id, position:{x,y}, data }]` 与 `[{ id, source, target, sourceHandle, targetHandle, type:'lineageEdge', data }]`；`sourceHandle` / `targetHandle` 直接用 `字段名` 作为 Handle id（与 `OrchNode.vue` 的 `:id="p.id"` 一致），未解析边两端用节点级默认 Handle（`FIELD_ANY`）。
5. **端口位置**：由 `Handle` 在节点内部按字段行绝对定位（`right:-6px; top: 行中心`），不需要外部算 y 坐标——这正是复用 vue-flow 省下来的部分。
6. **表级视图**：节点不渲染字段行，只用节点级 `source/target` Handle，边为一条任务线；标签位置由 `getSmoothStepPath` 的 `labelX/labelY` 给。
7. **视口**：`fitView({ padding: 0.15, maxZoom: 1 })`；`min-zoom 0.4` / `max-zoom 2`；`Background` 点阵；隐藏 `MiniMap`（血缘节点少，小地图反而干扰）。
8. **折叠/展开**：点节点上的 `N more` 时把对应节点 `hidden=true`，不重建整图；展开时按需拉一跳（二期）。

### 性能

- 画布节点/边数受 60 节点 / 800 边上限约束（后端截断）。
- 高亮通过 `highlight` 集合驱动 class，不修改 nodes/edges 数组本身，避免 vue-flow 重新计算边路径。
- 大图（>200 边）时关闭常驻边标签，仅悬停/高亮时显示（`EdgeLabelRenderer` 按需渲染）。
- 切换视图/范围时才做一次 `fitView`，拖拽与缩放不触发布局重算。

## 后端实现设计

- `lineage/LineageGraphService`：承接对象列表统计、图组装、字段上下游、任务视图。
  - 对象列表：对 `task_field_lineage` 做一次聚合（按对象分组统计上下游 distinct 对象数），与 `data_objects` LEFT JOIN，Java 侧合并排序；结果按 `(objectCount, edgeCount)` 做 30s 内存缓存，任务发布时清空（`TaskLineageService.refresh` 回调）。
  - 图组装：先按 `depth` 做无向 BFS 取节点集合（SQL 侧用 `source_*` / `target_*` 双向 `IN` 查询逐层展开，最多 3 轮），再一次性取这些节点间的边；节点字段批量查 `data_object_fields`（按 object_id `IN`）。
  - 表级合并：Java 侧按 `(from,to,taskId)` 聚合，统计 `fieldCount` 与 `kinds`。
- `lineage/LineageController`：四个 GET 接口 + `@ExceptionHandler`（404 语义用 `ResponseStatusException`）。
- 复用现有 `TaskLineageStore`，新增按 `(sourceId, schema, table)` 的查询与按 field 过滤的上下游查询；不改表结构，只补索引。
- 不做跨任务递归 SQL（避免深递归与 N+1）；跳数展开在服务层控制轮次。

## 边界与已知限制

1. **只反映当前发布版本**：历史版本血缘不保留，任务重新发布后旧边消失。
2. **未解析边界**：`transform.sql` 的复杂 SELECT、DML 写入、未识别表达式只能到表级，界面以「未解析」明示；不推测字段映射。
3. **结构漂移**：对象结构重新发布后字段可能改名/删除，但血缘边仍按旧字段名存在。一期按原样展示并标注「字段已不在当前结构中」；二期在结构发布时联动清理（与旧的人工血缘清理逻辑不同，这里需要保留边、只做标注，因为任务是事实来源）。
4. **同源同名跨模式**：V63 起匹配带 schema；历史数据 schema 为空时按空串匹配，可能存在历史误配，需在迁移说明中提示。
5. **联邦/跨源任务**：一条任务跨多个数据源时按 `source_id` 分别成节点，画布不做"物理位置"分组。
6. **规模**：超出上限截断，不提供"加载更多"（避免误以为全量）；二期可考虑按任务逐层展开。

## 验收标准

- 菜单「数据资产 → 数据血缘」可见（拥有 `data.lineage.read` 时），页面显示「只读」与自动解析说明；无权限账号不可见菜单，直接访问接口返回 403。
- 新建任务 → 配置来源表/字段映射/去向表 → 发布后，血缘页面无需任何手工操作即可查到对应表与字段链路，任务版本号与发布版本一致。
- 重新发布修改映射后，页面展示新链路，旧链路消失；删除任务后，相关链路消失，对象回到「未接入血缘」。
- 字段级点击字段可高亮多跳链路，右侧正确显示每个来源/去向的任务名、版本、转换类型与处理过程。
- 详情「直接 / 全部」切换可用：「全部」按层级分组列出到链路尽头（或遇未解析中断），每行带正确跳数；链路超过上限时显示截断提示，不静默丢行。
- 表级视图按任务聚合展示，标签为「任务名 v版本」，多任务不重叠。
- 范围 1 层/2 层/全部 切换后节点集合符合无向跳数语义，且自动适应画布。
- 未解析任务（DML 脚本写入）显示表级虚线 + 「未解析」标签，详情给出原因，不显示伪造字段。
- 空对象显示可解释空状态与「前往处理任务」入口。
- 窄屏 1180 / 900 下三栏可正常降级，无横向溢出与文字截断造成的歧义。
- 单测覆盖：`lineage-layout` 分层与列分配、表级合并、字段上下游、跳数展开与截断、权限路由；接口层用 H2 集成测试验证四个端点。

## 分期

- **一期（本次）**：菜单与权限、四个接口、画布（表级/字段级、范围、高亮、缩放）、详情三视图、空/错/截断状态。
- **二期**：BI 数据集与数据服务 SQL 血缘接入、影响分析（字段删除前下游清单）、按任务逐层展开、导出与分享。
