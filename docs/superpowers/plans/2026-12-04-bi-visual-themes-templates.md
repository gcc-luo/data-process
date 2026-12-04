# BI 视觉主题、组件外框与模板 实施计划（阶段 3.5）

> 设计见 `docs/superpowers/specs/2026-12-04-bi-visual-themes-templates-design.md`。分支：`feat/bi-phase35-themes`（从最新 `main` 切出）。每个任务独立提交，完成后跑对应验证。

## 任务总览

| # | 任务 | 主要文件 | 验证 |
|---|---|---|---|
| 1 | 主题令牌与内置 8 套主题 | 新增 `bi-theme.js`、`tests/bi-theme.test.js` | `node --test` |
| 2 | 图表选项接入主题对象与视觉增强 | 改 `bi-chart-model.js`、扩 `tests/bi-dashboard.test.js` | `node --test` |
| 3 | 外框组件 `BiFrame.vue` 与背景系统 | 新增 `BiFrame.vue`、`bi-background.js` | build |
| 4 | 仪表板接入主题面板（含旧数据兼容） | 改 `BiDashboardEditor.vue`、`BiChartRenderer.vue` | build + 单测 |
| 5 | 大屏接入主题/外框/背景，并保持旧配置兼容 | 改 `BiScreenEditor.vue`、`bi-screen-model.js` | build + 单测 |
| 6 | 大屏新增组件：图片、时钟、过滤；轮播与定时刷新 | 改 `BiScreenEditor.vue`、`bi-screen-model.js` | 单测 + build |
| 7 | 后端：大屏保存时校验图片/背景（协议与大小）与兼容读取 | 改 `BiScreenStore.java`、新增测试 | `mvn test -Dtest=Bi*Test` |
| 8 | 模板：导出/导入 + 10 套内置模板 | 新增 `bi-template.js`、`templates/*.json`、对话框 | 单测 + build |
| 9 | 第二批（可选）：词云、基础中国地图 | 评估许可后单独立项 | — |
| 10 | 全量验证、浏览器冒烟、合并 | — | 全部命令 |

## 任务细节

### 任务 1：主题令牌
- 创建 `frontend/src/bi/bi-theme.js`：`BI_THEMES`（8 套，字段见设计 §4.1）、`resolveTheme(input)`（字符串 id / 旧值 `light`、`dark`、`ocean`、`graphite`、`paper` / 对象 + overrides）、`themeToCssVars(theme)`。
- 测试：8 套主题字段完整；旧值映射；未知 id 回退；overrides 合并；对比度粗检（文字色与面板色亮度差 ≥ 阈值）。

### 任务 2：图表视觉增强
- `buildEChartsOption` 第四参数接受主题对象或旧字符串；`resolveThemeTokens` 改为读主题字段。
- 新增 `styleConfig.gradient`、`barRadius`、`seriesColors`；饼图/环形图圆角扇区；面积图渐变；背景透明。
- 保持现有 7 个测试通过，新增主题对象与渐变用例。

### 任务 3：外框与背景
- `BiFrame.vue`：props `frameId`、`accent`；9 种 SVG/CSS 外框；内容通过默认插槽。
- `bi-background.js`：`buildBackgroundStyle(bg)` 返回 CSS（纯色/渐变/纹理/图片）；`validateImageSource(src)`（协议、大小 ≤ 2 MB、类型）。

### 任务 4：仪表板接入
- `canvasStyle.themeId/themeOverrides`、`BiDashboardEditor` 主题抽屉改为卡片网格 + 背景设置 + 默认外框。
- 组件容器用 `BiFrame`；根节点注入 CSS 变量；旧 `theme: light|dark` 读取时自动映射，保存时写入新字段。

### 任务 5：大屏接入
- `config.themeId/themeOverrides`、`item.style.frameId/opacity`；右侧面板新增「画布」页签与外框选择；旧 `ocean/graphite/paper` 映射。

### 任务 6：大屏新增组件
- `screenComponents` 增加 `image`、`clock`、`filter`；`createScreenItem` 补默认属性。
- 页面轮播：`screen.config.carouselSeconds`，投屏模式生效；定时刷新 `refreshSeconds`；编辑模式不触发。
- 过滤组件复用 `BiFilterWidget`，作用于本页图表，经 `mergeChartFilters` 合并。

### 任务 7：后端校验
- `BiScreenStore` 保存前遍历 `pages_json`/`config_json`：图片和背景若为 data URL 则校验类型与 ≤ 2 MB，http/https 校验协议，其余拒绝（`IllegalArgumentException` → 400）。
- 测试：合法/超限/非法协议三种；旧 JSON 读取通过。

### 任务 8：模板
- `bi-template.js`：`exportTemplate(kind, detail)`（去除数据集 id）、`importTemplate(json)`（校验 version/kind）、`bindDatasets(template, datasetFields)`（按字段名匹配）。
- UI：仪表板/大屏页「导出模板」「从模板新增」；套用前若覆盖当前内容用 `ElMessageBox.confirm`（warning）。
- 内置 10 套 JSON 模板自行设计，放 `frontend/src/bi/templates/`。

### 任务 10：收尾
- `node --test frontend/tests/*.test.js`、`npm --prefix frontend run build`、`mvn -f backend/pom.xml test -Dtest="Bi*Test,OrganizationNavigationTest,ApplicationTest"`。
- 浏览器冒烟：新建仪表板和大屏，各切换主题、外框、背景，导出再导入模板，大屏投屏轮播。
- 合并到 `main` 与推送由用户确认后进行。

## 执行方式
子代理配额恢复前由我直接实现；每个任务完成后提交并汇报，涉及视觉的任务给出截图供你确认。
