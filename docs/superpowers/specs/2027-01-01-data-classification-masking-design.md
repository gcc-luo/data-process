# 数据分级分类与脱敏一期设计

## 意图与为什么

当前平台存在合规硬伤：任何拥有数据源/对象/数据集查询权限的人，都能在数据服务、BI 图表、智能问数三条链路读到全部明文，身份证、手机号、银行卡号等敏感字段没有分级、没有脱敏。本模块补齐这一治理内核，让敏感数据在查询结果层按级别动态脱敏，贯穿三条查询链路，同时建立可管理的字段级分级标准。

## 目标

- 建立字段级三级分级标准：公开（PUBLIC）、内部（INTERNAL）、机密（CONFIDENTIAL）。
- 提供自动识别规则，对新登记/刷新字段按规则推荐级别（身份证、手机号、银行卡号、邮箱、密码等）。
- 建立字段级脱敏规则，按级别配置默认脱敏策略（遮盖、哈希、置空、保留前后缀等）。
- 在三条查询链路的**查询结果层**统一脱敏，不动底表、不改存储。
- 基于当前用户角色/权限区分「可看明文」与「仅看脱敏」，无明文权限者拿到的结果是脱敏后的值。
- 分级与脱敏配置可管理、可审计（谁在何时改了什么）。

## 非目标（anti-goals）

- 不做存储层加密/落盘加密（一期只做查询结果层动态脱敏，不动历史数据）。
- 不做列级血缘、数据质量、指标平台（属后续阶段）。
- 不做「绝对禁止查询敏感字段」的硬阻断（一期是脱敏而非拦截；字段级禁查留后续）。
- 不做跨系统分发、MDM 主数据深化。

## 约束

- 三条链路的结果行都是 `List<Map<String,Object>>`，脱敏要在这层统一注入，避免分别改写 SQL。
- 查询结果的列名可能是别名或表达式（如 `SUM(amount)`、`u.phone`），不能简单等于物理字段名，脱敏匹配需要「物理字段身份 → 输出列」的映射。
- 分级标签要挂在物理字段身份上：`(sourceId, catalog, schema, table, column)`，与 `data_object_fields` 的 `object_id + field_name` 对齐。
- 脱敏必须在分页/聚合后、序列化前执行，且不影响 count、聚合、排序等上游 SQL 语义（即只改最终返回的单元格值）。
- 权限判定沿用 `SecurityContextHolder` 的 `AccountPrincipal` 与既有权限体系，不另造一套鉴权。

## 方案对比

### 方案 A：查询结果层统一脱敏服务（已选）

在三条执行链路各自返回 `List<Map<String,Object>>` 的汇聚点前，注入一个 `DataMaskingService`，根据「当前用户 + 输出列映射到的物理字段级别」对单元格值做脱敏。

- 优点：改动集中，不动 SQL 与存储；三条链路共用一套规则；风险低、可灰度。
- 缺点：需要可靠的「输出列 → 物理字段」映射；聚合结果列无法精确脱敏（见「遗留给实现者」）。

### 方案 B：SQL 改写层脱敏（未选）

在 SQL 生成时用 `CASE WHEN` / 数据库脱敏函数改写查询。

- 缺点：需要为 MySQL/PostgreSQL/SQL Server 等各写方言脱敏函数；聚合、JOIN、子查询场景极易破坏语义；改动面大、易出错。

### 方案 C：存储层加密 + 查询层解密（未选）

底表加密存储，查询时按权限解密或遮盖。

- 缺点：要迁移历史数据、改造写入链路，一期成本最高；与「结果层脱敏」定位不符。

结论：选 A。查询结果层统一脱敏，能最快补齐合规底线，且对现有三条链路侵入最小。

## 分级模型

- 级别枚举：`PUBLIC`（公开）、`INTERNAL`（内部）、`CONFIDENTIAL`（机密）。
- 分级作用域：字段级。表级级别可作为字段未单独分级时的兜底（默认 PUBLIC）。
- 分级数据挂载：新增 `column_classifications` 表，主键为 `(source_id, catalog_name, schema_name, table_name, column_name)`，冗余 `object_id` 便于从数据对象页进入管理；记录 `level`、`识别方式`（MANUAL/AUTO）、`updated_by`、`updated_at`。
- 自动识别规则：正则匹配字段名（`phone`、`mobile`、`id_card`、`card_no`、`bank`、`email`、`password`、`secret` 等）与采样值（11 位手机号、18 位身份证、银行卡号 Luhn 校验、邮箱格式），命中即推荐 CONFIDENTIAL，人工可覆写。

## 脱敏模型

- 脱敏策略枚举：`NONE`（不脱敏）、`MASK`（遮盖，如 `138****1234`）、`HASH`（哈希）、`EMPTY`（置空）、`PARTIAL`（保留首尾）。
- 默认策略按级别：PUBLIC → NONE；INTERNAL → PARTIAL；CONFIDENTIAL → MASK。
- 每级可配置默认策略，字段可单独覆写策略。
- 脱敏决策：当前用户若拥有该敏感字段的「明文查看」权限（新权限点，如 `data.mask.view_plaintext` 或按角色），则返回明文；否则按字段级别+策略脱敏。

## 三条链路接入点

1. **数据服务**：`ServiceQueryExecutor` 的 `executeObjectQuery` / `executeSqlQuery` 汇聚到 `runPaged` 返回前，调用脱敏服务。
2. **BI**：`BiQueryEngine.executeRawSql` 的 `readRows` 汇聚点返回前调用；预览、图表查询、字段候选值共用。
3. **智能问数**：`AskDataQueryExecutor.runOnSource` 与 `executeWithStatement` 返回 `QueryExecutionResult` 前调用。

三者都需在调用点传入「输出列 → 物理字段身份」的映射上下文；脱敏服务只做值变换，不改列结构。

## 前端管理页

在数据对象详情（`SchemaEditor.vue` / `ObjectEditor.vue`）的字段列表增加「敏感级别」列与「脱敏策略」列，支持逐字段设置级别（公开/内部/机密）与策略（跟随级别/遮盖/哈希/置空/部分遮盖）。提供「自动识别」按钮，按规则批量推荐级别，人工确认后落库。分级操作沿用 `ElMessageBox.confirm` 的确认规范（warning 类型，取消/Escape 不提交）。

可选：新增独立的「数据分级」总览页，按级别/数据源/目录筛选全部已分级字段，便于审计。

## 权限

- 新增权限点（纳入 `PermissionCatalog` 与角色）：
  - `data.classification.manage`：配置字段分级与脱敏策略。
  - `data.mask.view_plaintext`：查看敏感字段明文（默认仅授予数据所有者/管理员；未授予者一律看到脱敏值）。
- 服务端强制校验：即使前端隐藏明文，后端在脱敏服务里仍按 `SecurityContextHolder` 的权限重新判定，杜绝绕过。

## 审计

- 分级与策略变更写 `audit_events`，记录操作人、时间、字段身份、旧值、新值。
- 脱敏命中可记录到 `askdata`/服务查询日志的脱敏标记（可选，一期最小化：仅记录「本次查询是否触发脱敏」布尔，不落敏感原文）。

## 遗留给实现者（builder 自行决策）

- 「输出列 → 物理字段」映射在别名/表达式场景下的精确性：一期以「列名精确匹配物理字段名」为匹配口径，聚合/别名列暂不脱敏（记录为已知限制）。
- 联邦查询（Calcite）场景下脱敏上下文如何随 `sqlNodes` 传递。
- 具体正则规则与采样值识别阈值（识别频率、误报处理）。
- `column_classifications` 与 `data_object_fields` 的一致性维护时机（字段重命名/删除时的联动）。

## 验收

- 配置某字段为 CONFIDENTIAL 后，无 `data.mask.view_plaintext` 权限的用户在数据服务、BI、智能问数三条链路查询该字段，均返回遮盖值；有权限用户返回明文。
- 自动识别能对 `phone`、`id_card`、`bank_card`、`email` 字段推荐 CONFIDENTIAL，人工可改回。
- 分级/策略变更写入审计日志，可追溯。
- 分级操作取消或关闭弹框时不提交；确认后刷新字段列表并提示结果。
- 空结果、聚合列、无分级字段等场景不报错、不误脱敏。
