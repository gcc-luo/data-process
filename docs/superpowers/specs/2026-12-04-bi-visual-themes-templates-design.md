# BI 视觉主题、组件外框与模板 设计（阶段 3.5）

## 1. 背景与目标

阶段二（仪表板）和阶段三（大屏编辑器，已在 `main`）功能已具备，但视觉单薄：仪表板只有 `light/dark` 两个值，大屏只有 3 套仅改背景/文字色的主题，组件是统一白色卡片，图表为 3 套固定纯色色板。

目标：建立**统一的视觉主题系统**，让仪表板与大屏共用同一套设计令牌，并补齐组件外框、背景、图表样式增强、模板导入导出，以及大屏缺失的组件。

非目标：不做主题市场/在线模板分发；不做地图下钻（地图仅做基础着色，列入第二批）。

## 2. 合规约束

- 全部原创：配色值、SVG 边框、背景纹理、模板内容均自行设计，**不得复制 DataEase（GPLv3 + logo 条款）的任何代码、配色、图片、模板文件**。
- 仅使用已有 MIT/Apache-2.0 依赖，不新增依赖（词云若需要，评估 `echarts-wordcloud`（Apache-2.0）后再定）。
- 中国地图 GeoJSON 须使用许可明确的数据源并在 `docs` 记录来源与许可；未确认前不入库。

## 3. 现状（已核对 `main`）

- 大屏：`frontend/src/bi/BiScreenEditor.vue`、`BiScreens.vue`、`bi-screen-model.js`；后端 `bi/screen/*`，迁移 V50（大屏表）、V51（已发布快照）。
- 仪表板：`BiDashboardEditor.vue`，`canvasStyle` 含 `theme/backgroundColor/linkages`。
- 图表：`bi-chart-model.js` 的 `resolveThemeTokens(theme)` 只区分 light/dark；`COLOR_PALETTES` 3 套。

## 4. 设计

### 4.1 主题对象（设计令牌）
新增 `frontend/src/bi/bi-theme.js`，导出 `BI_THEMES`（内置 8 套）与 `resolveTheme(id | object)`。主题字段：

| 分组 | 字段 |
|---|---|
| 画布 | `canvasBackground`（纯色/渐变 CSS 值）、`canvasPattern`（none/grid/dots） |
| 组件 | `panelBackground`、`panelBorderColor`、`panelBorderWidth`、`panelRadius`、`panelShadow`、`panelOpacity`、`panelBlur` |
| 文字 | `textColor`、`subTextColor`、`titleColor`、`titleSize`、`titleAlign` |
| 图表 | `palette`（颜色数组）、`gradient`（bool）、`axisLineColor`、`splitLineColor`、`tooltipBg`、`tooltipBorder`、`chartDark`（bool） |
| 强调 | `accent` |

内置主题（名称原创）：深空蓝、科技青、暗夜紫、石墨金、商务白、清新绿、暖阳橙、极简灰。

主题通过 CSS 变量（`--bi-panel-bg` 等）注入画布根节点；`buildEChartsOption(chartType, data, style, theme)` 的 `theme` 参数从字符串扩展为主题对象，旧字符串 `light/dark` 自动映射到 `商务白/深空蓝`，保持向后兼容。

### 4.2 持久化与兼容
- 仪表板：`canvasStyle.themeId`（内置主题 id）+ 可选 `canvasStyle.themeOverrides`（覆盖字段）。读取旧数据时 `theme: 'light'|'dark'` 映射到内置主题。
- 大屏：`config.themeId` + `config.themeOverrides`；旧 `ocean/graphite/paper` 映射到新主题。
- 单组件覆盖：`item.style`（大屏）/ chart `styleConfig.frame`（仪表板），字段为 `frameId`、`background`、`opacity`、`titleDecor`。**无需新增数据库表或迁移**，均在既有 JSON 字段内扩展。

### 4.3 组件外框库
新增 `frontend/src/bi/BiFrame.vue`，纯 SVG + CSS，`frameId` 取值 8–10 种：`none`、`plain`（细线）、`corner`（四角折线）、`glow`（发光描边）、`titlebar`（渐变标题栏）、`glass`（毛玻璃）、`dash`（虚线）、`double`（双线）、`tech-notch`（切角）。颜色取主题 `accent`。仪表板与大屏的组件容器统一用 `BiFrame` 包裹。

### 4.4 背景系统
- 画布背景：纯色、渐变（线性/径向，预设 + 自定义两色）、纹理（grid/dots，CSS 渐变实现）、背景图。
- 背景图：上传转为 data URL，限制 ≤ 2 MB、png/jpg/webp；也允许 http/https 地址。后端保存时校验 URL 协议与大小。

### 4.5 图表视觉增强
`bi-chart-model.js` 增加：色板渐变（`LinearGradient` 由两色生成）、柱状图圆角、面积图渐变填充、饼图/环形图圆角扇区与间隔、坐标轴/网格线/图例文字取主题色、图表背景默认透明；`styleConfig` 新增 `gradient`、`barRadius`、`seriesColors`（每序列自定义）。

### 4.6 大屏缺失组件
- 图片（http/https 或 data URL，≤ 2 MB）、实时时钟（格式可选）、过滤组件（复用 `BiFilterWidget`，作用于同页图表）。
- 页面轮播（间隔秒数，编辑页面时关闭）、定时刷新（图表 `refreshKey` 递增）。
- 联动与下钻：沿用仪表板的 `linkageState`，限定页内联动。

### 4.7 模板
- 导出：把仪表板/大屏序列化为 `{ kind, version, name, themeId, config, pages|layout, charts }` JSON，**去除数据集 id**，图表保留 `queryConfig` 的字段名并标记 `datasetBinding: null`。
- 套用：新增时选择模板 → 选择数据集（按字段名自动匹配，匹配不上的图表标记待绑定）。
- 内置模板 10 套（5 仪表板 + 5 大屏），随前端打包为静态 JSON（`frontend/src/bi/templates/*.json`），自行设计。
- 本阶段不新增后端表；自定义模板先支持“导出/导入 JSON 文件”，后续阶段四再做服务端模板管理。

### 4.8 主题面板 UI
- 仪表板编辑器：「主题与背景」抽屉升级为：主题卡片网格（缩略预览）、背景设置、组件外框默认值。
- 大屏编辑器：右侧属性面板增加「画布」页签（主题、背景）与「外框」选择；选中组件时显示组件级覆盖。
- 遵守 `AGENTS.md`：任何删除/覆盖操作使用 `ElMessageBox.confirm` 警告弹框（例如“套用模板将覆盖当前内容”）。

## 5. 错误处理
- 未知 `themeId`、缺失字段：回退到默认主题，不抛错。
- 背景图/图片超限或类型非法：前端提示，后端保存时拒绝（400）。
- 模板 JSON 版本不兼容或字段缺失：导入时给出明确错误，不部分导入。

## 6. 测试
- 前端单测（`node --test`）：`resolveTheme` 兼容映射与覆盖合并、`buildEChartsOption` 主题对象/旧字符串两种入参、渐变与圆角选项、模板导出去绑定与导入字段匹配、轮播计时纯函数。
- 后端：保存大屏时图片/背景校验（400/通过）、旧配置读取不报错。
- 构建：`npm --prefix frontend run build`；浏览器冒烟：切换 8 套主题、套用外框、导入导出模板。

## 7. 风险
- 图表色板与组件外框在深浅主题下的对比度，需逐套目测。
- 单个大屏 JSON 因 data URL 背景图变大：以 2 MB 上限与提示缓解。
- 词云与地图依赖外部数据/包：放第二批，评估许可后再做。
