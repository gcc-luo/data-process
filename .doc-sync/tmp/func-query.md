### 3.X 数据集策略查询总览（FUNC-QUERY）

#### 3.X.1 功能说明

| 项目 | 内容 |
|---|---|
| 功能描述 | 作为数据集策略配置和查询的入口总览，提供数据集列表浏览、数据集登记（从物理表创建）、字段刷新、数据集删除，以及按角色配置/查看/撤销数据集访问策略（部门字段、范围、字段授权模式）。 |
| 触发条件 | 管理员在数据资产页面进入数据集标签页执行登记、刷新或删除操作；或进入策略配置面板为角色设置部门字段和字段访问模式；查询用户在数据查询页面加载可访问数据集列表。 |
| 前置条件 | 数据源已登记且可用；物理表/视图存在且可被 `DatabaseInspector` 读取字段元数据；角色和部门组织已配置（策略配置时）。 |
| 执行角色及权限 | 数据集 CRUD 分别需 `datasource.dataset.read`、`datasource.dataset.create`、`datasource.dataset.delete`、`datasource.dataset.refresh`；策略管理需 `datasource.dataset.manage_policy`；可访问数据集列表需 `datasource.query.read`。 |
| 输入 | 数据集登记：数据源编号、名称、物理位置（catalog/schema/table）；策略配置：数据集编号、部门字段、角色编号、范围和字段授权映射；列表和策略查看仅需数据集编号。 |
| 输出 | 数据集列表含字段快照；策略查看返回部门字段和各角色规则；登记返回新数据集编号；刷新返回新增字段数；删除和策略撤销返回 204。 |
| 后置条件 | 登记写入 `datasets` 和 `dataset_fields` 并记录审计；刷新追加新字段；删除移除数据集登记（外键约束保护）；策略配置替换角色规则和字段授权；可访问列表只读不修改数据。 |

#### 3.X.2 输入与输出规则

| 参数 / 数据项 | 类型 | 必填 | 校验 / 默认值 | 含义 |
|---|---|---|---|---|
| `sourceId` | long | 登记时是 | 数据源须存在 | 目标数据源编号 |
| `name` | string | 登记时是 | 去空格后 1–160 字符，数据集间唯一 | 数据集显示名称 |
| `catalog` / `schema` / `table` | string | `table` 登记时是 | 各不超过 255 字符；`catalog`/`schema` 可为 null，规范化为空串 | 物理表位置 |
| `fields` | Field[] | 登记时是 | 1–1000 项；每项 `name` 非空且 ≤255、`dataType` 非空且 ≤128；名称不重复 | 由 `DatabaseInspector` 提取的字段快照 |
| `id`（路径参数） | long | 刷新/删除/策略操作时是 | 正整数且数据集须存在 | 数据集编号 |
| `departmentField` | string | 策略配置时是 | 须为该数据集已有字段；数据类型须匹配数值模式（`*INT*`、`NUMERIC`、`DECIMAL`、`NUMBER`） | 部门编号对应的字段名 |
| `roleId` | long | 策略配置/撤销时是 | 角色须存在于 `roles` 表 | 目标角色编号 |
| `scope` | AccessPolicy.Scope | 策略配置时是 | 不可为 null | 部门范围计算方式 |
| `fields`（策略） | Map\<String, Field\> | 策略配置时是 | 1–1000 项；键须为数据集已有字段名；值为 `FULL` 或 `MASKED` | 角色对各字段的访问模式 |
| 列表响应 | Dataset[] | 成功时返回 | 含 `id`、`sourceId`、`name`、`catalog`、`schema`、`table`、`fields` | 全部已登记数据集及字段快照 |
| 策略响应 | PolicyView | 成功时返回 | 含 `departmentField` 和各角色的 `roleId`、`scope`、`fields` | 当前数据集策略配置全貌 |
| 可访问列表响应 | Accessible[] | 成功时返回 | 含 `id`、`name`、`fields`（当前用户可见字段名列表） | 当前用户有权查询的数据集 |

#### 3.X.3 业务处理流程

FUNC-QUERY 涵盖五条主要操作路径：数据集列表查看、数据集登记、字段刷新、数据集删除和策略管理（配置/查看/撤销）。以下分别描述，再以总览流程图汇总。

**数据集列表查看**：控制器直接调用 `DatasetStore.list()`，按 `id` 排序返回全部数据集及其字段快照。无额外过滤或权限裁剪（权限由路由层 `datasource.dataset.read` 控制）。

**数据集登记**：控制器接收请求后先查找数据源（不存在返回 404），再通过 `DatabaseInspector` 连接实际业务数据库读取物理表字段元数据，然后调用 `DatasetStore.create()` 在事务内插入 `datasets` 和 `dataset_fields`，成功后记录审计。

**字段刷新**：控制器先查找数据集（不存在返回 404），锁定数据源后重新读取物理字段。`DatasetStore.refreshFields()` 在事务内锁定数据集行，对比已有字段——已有字段的元数据若发生变化则返回 409 冲突；仅追加新增字段，不修改已有字段。

**数据集删除**：`DatasetStore.delete()` 执行 `DELETE FROM datasets WHERE id=?`。若存在关联的策略、报表、服务或数据对象，外键约束触发 `DataIntegrityViolationException`，控制器返回 409。

**策略管理**：
- **配置**：`DatasetPolicyStore.configure()` 在事务内锁定数据集行，检查部门字段类型、字段存在性和角色存在性；若数据集已有不同部门字段且其他角色依赖原字段则返回 409；替换目标角色的规则和字段授权记录。
- **查看**：`DatasetPolicyStore.listPolicies()` 在事务内锁定数据集行，读取部门字段和全部角色策略。
- **撤销**：`DatasetPolicyStore.revoke()` 在事务内锁定数据集行，删除目标角色的字段授权和规则记录。

**可访问数据集列表**：`DatasetPolicyStore.accessible()` 根据当前用户编号关联角色和权限，查询具有 `datasource.query.read` 权限的数据集，然后逐个调用 `resolve()` 获取可见字段。

```mermaid
flowchart TD
    A[用户进入数据集管理或查询页面] --> B{操作类型}
    B -->|查看列表| C[GET /api/datasets]
    B -->|登记数据集| D[POST /api/datasets]
    B -->|刷新字段| E[POST /api/datasets/id/refresh]
    B -->|删除数据集| F[DELETE /api/datasets/id]
    B -->|策略管理| G{策略子操作}
    B -->|查看可访问| H[GET /api/accessible-datasets]
    C --> C1[DatasetStore.list 查询全部数据集及字段]
    D --> D1[查找数据源 → Inspector 读取物理字段 → 事务写入 datasets + dataset_fields → 审计]
    E --> E1[锁定数据源 → Inspector 重读字段 → 事务对比追加新字段 → 审计]
    F --> F1[事务删除 datasets → 外键约束保护 → 审计]
    G -->|配置| G1[POST /api/datasets/id/policies]
    G -->|查看| G2[GET /api/datasets/id/policies]
    G -->|撤销| G3[DELETE /api/datasets/id/policies/roleId]
    G1 --> G1a[事务内锁定数据集 → 校验部门字段类型/字段/角色 → 替换角色规则和字段授权 → 审计]
    G2 --> G2a[事务内锁定数据集 → 读取部门字段和各角色策略]
    G3 --> G3a[事务内锁定数据集 → 删除角色字段授权和规则 → 审计]
    H --> H1[按用户角色和权限过滤数据集 → 逐个解析可见字段]
```

| 步骤 | 执行主体 | 处理动作 | 条件 / 分支 | 输出或副作用 |
|---|---|---|---|---|
| 1 | 前端 / 控制器 | 路由请求到对应处理方法 | 路由权限不满足 | 返回 403 |
| 2 | DatasetController / DatasetQueryController | 校验路径参数和基本请求体 | 参数缺失或数据集不存在 | 返回 400/404 |
| 3 | DatasetStore / DatasetPolicyStore | 在事务内执行数据操作（CRUD 或策略替换） | 外键冲突、字段类型不合规、部门字段被其他角色依赖 | 返回 409/400 |
| 4 | DatabaseInspector（仅登记/刷新） | 连接实际业务数据源读取物理字段元数据 | 连接失败或元数据异常 | 返回 502/400 |
| 5 | AuditLog | 成功操作记录审计事件 | — | 写入 `audit_events` |

#### 3.X.4 业务规则

| 规则编号 | 触发条件 | 判断逻辑 | 处理结果 |
|---|---|---|---|
| QUERY-01 | 数据集登记 | `name` 去空格后为空或超过 160 字符，`table` 为空或超过 255 字符，字段列表为空或超过 1000 项，字段名重复 | 返回 400（Invalid dataset metadata）。 |
| QUERY-02 | 字段刷新 | 已有字段的 `name`/`dataType`/`nullable` 与物理表当前元数据不一致 | 返回 409（Existing fields changed）。 |
| QUERY-03 | 字段刷新 | 数据源无法锁定（已被删除或并发修改） | 返回 404。 |
| QUERY-04 | 数据集删除 | 存在 `dataset_role_rules`、`data_objects.dataset_id` 或其他外键引用 | 返回 409（Dataset has existing policies, reports or services）。 |
| QUERY-05 | 策略配置 | `departmentField` 的数据类型不匹配数值模式（`*INT*`、`NUMERIC`、`DECIMAL`、`NUMBER`） | 返回 400（Department field must contain numeric department IDs）。 |
| QUERY-06 | 策略配置 | 数据集已设置不同 `departmentField` 且其他角色已有策略依赖原字段 | 返回 409（Department field is used by other roles）。 |
| QUERY-07 | 策略配置 | `roleId` 在 `roles` 表中不存在，或 `fields` 中的字段名不在数据集字段中 | 返回 400（Unknown role / Unknown dataset field）。 |
| QUERY-08 | 可访问数据集 | 用户无 `datasource.query.read` 权限或用户已禁用 | 返回空列表或 403。 |

#### 3.X.5 模块交互与时序

```mermaid
sequenceDiagram
    participant U as 前端
    participant DC as DatasetController
    participant DQC as DatasetQueryController
    participant DS as DatasetStore
    participant DPS as DatasetPolicyStore
    participant DI as DatabaseInspector
    participant DSS as DataSourceStore
    participant AL as AuditLog
    participant DB as 平台数据库

    Note over U,DB: 数据集列表
    U->>DC: GET /api/datasets
    DC->>DS: list()
    DS->>DB: SELECT FROM datasets + dataset_fields
    DB-->>DS: 数据集行和字段
    DS-->>DC: Dataset[]
    DC-->>U: JSON 数组

    Note over U,DB: 数据集登记
    U->>DC: POST /api/datasets {sourceId, name, catalog, schema, table}
    DC->>DSS: find(sourceId)
    DSS-->>DC: DataSource 定义
    DC->>DI: columns(source, password, catalog, schema, table)
    DI->>DB: 连接业务数据源读取元数据
    DB-->>DI: 字段列表
    DI-->>DC: Column[]
    DC->>DS: create(sourceId, name, catalog, schema, table, fields)
    DS->>DB: INSERT datasets + INSERT dataset_fields（事务）
    DB-->>DS: 新 id
    DS-->>DC: id
    DC->>AL: success(authentication, "dataset.create", "dataset", id)
    DC-->>U: 201 {id}

    Note over U,DB: 策略配置
    U->>DQC: POST /api/datasets/{id}/policies {departmentField, roleId, scope, fields}
    DQC->>DPS: configure(id, departmentField, roleId, scope, fields)
    DPS->>DB: SELECT ... FOR UPDATE（锁定数据集）
    DPS->>DB: 校验部门字段类型、字段存在性、角色存在性
    DPS->>DB: UPDATE department_field; DELETE + INSERT role_rules/role_fields（事务）
    DB-->>DPS: 完成
    DQC->>AL: success(authentication, "dataset.policy", ...)
    DQC-->>U: 204

    Note over U,DB: 可访问数据集
    U->>DQC: GET /api/accessible-datasets
    DQC->>DPS: accessible(userId)
    DPS->>DB: JOIN datasets/roles/user_roles/role_permissions/users
    DB-->>DPS: 可访问数据集 id/name
    DPS->>DPS: 逐个 resolve(userId, datasetId) 获取可见字段
    DPS-->>DQC: Accessible[]
    DQC-->>U: JSON 数组
```

`DatasetController` 处理数据集 CRUD，依赖 `DataSourceStore` 获取连接信息、`DatabaseInspector` 读取物理元数据、`DatasetStore` 持久化。`DatasetQueryController` 处理策略管理和可访问列表，依赖 `DatasetPolicyStore`。审计通过 `AuditLog` 在成功后写入。策略配置和撤销标注 `@Transactional`，与平台数据库组成单库事务；`DatabaseInspector` 连接外部业务数据源，不与平台库组成全局事务。

#### 3.X.6 状态及流转

| 当前状态 | 触发事件 | 转移条件 | 目标状态 | 副作用 |
|---|---|---|---|---|
| （不存在） | 登记数据集 | 数据源存在、物理表可读、参数合规 | 已登记（datasets 行存在） | 写入 datasets + dataset_fields，记录审计 |
| 已登记 | 刷新字段 | 数据源可锁定、物理字段可读、已有字段未变 | 已登记（字段可能增加） | 追加新 dataset_fields 行，记录审计 |
| 已登记 | 删除数据集 | 无外键引用（策略、对象、报表、服务） | （已删除） | 级联删除 dataset_fields，记录审计 |
| 已登记（无策略） | 配置角色策略 | 部门字段类型合规、字段和角色存在 | 已登记（含角色策略） | 写入 dataset_role_rules + dataset_role_fields，更新 department_field，记录审计 |
| 已登记（含角色策略） | 修改角色策略 | 同上；若更换部门字段须无其他角色依赖原字段 | 已登记（策略已替换） | 删除旧 role_rules/role_fields 再插入新记录，记录审计 |
| 已登记（含角色策略） | 撤销角色策略 | 角色策略存在 | 已登记（该角色策略已移除） | 删除 role_rules + role_fields，记录审计 |
| 已登记 | 删除数据集 | 存在策略引用 | 删除失败（409） | 无数据变更 |

```mermaid
stateDiagram-v2
    [*] --> 已登记: 登记成功
    已登记 --> 已登记: 刷新字段（追加新字段）
    已登记 --> 已登记_含策略: 配置角色策略
    已登记_含策略 --> 已登记_含策略: 修改/追加角色策略
    已登记_含策略 --> 已登记: 撤销角色策略
    已登记 --> [*]: 删除成功
    已登记_含策略 --> [*]: 删除成功（需先清除策略或级联）
```

注：删除时若存在 `dataset_role_rules` 等外键引用，数据库外键约束将拒绝删除（返回 409）。实际是否需要先手动撤销全部策略取决于外键是否配置了级联删除——当前 schema 中 `dataset_role_rules` 和 `dataset_role_fields` 的外键未设置 `ON DELETE CASCADE`，因此含策略的数据集无法直接删除。

#### 3.X.7 数据访问与一致性

| 设计项 | 实际实现 |
|---|---|
| 读取 / 写入表 | 读取：`datasets`、`dataset_fields`、`dataset_role_rules`、`dataset_role_fields`、`roles`、`user_roles`、`role_permissions`、`users`、`departments`；写入：`datasets`（INSERT/UPDATE/DELETE）、`dataset_fields`（INSERT，级联 DELETE）、`dataset_role_rules`（INSERT/DELETE）、`dataset_role_fields`（INSERT/DELETE）、`audit_events`（INSERT）。 |
| 事务边界与传播 | 数据集登记、刷新、删除和策略配置/撤销均标注 `@Transactional`，使用平台数据库单库事务。`DatasetStore` 内部使用 `TransactionTemplate` 确保原子性。`DatasetPolicyStore.resolve()` 使用 `REPEATABLE_READ` 只读快照事务。 |
| 并发控制 | 策略配置、查看、撤销和刷新均使用 `SELECT ... FOR UPDATE` 锁定 `datasets` 行；`configure()` 还检查其他角色的部门字段依赖。列表查看和可访问数据集查询不加锁。 |
| 幂等机制 | 数据集登记每次创建新行（名称唯一约束防止重复）；策略配置采用先删后插的替换语义，同一请求重复执行结果一致；刷新字段仅追加不存在的字段，重复执行无新增时返回 `added=0`。 |
| 数据删除与恢复 | 数据集删除为物理删除（`DELETE FROM datasets`），`dataset_fields` 通过 `ON DELETE CASCADE` 级联删除；策略撤销为物理删除角色相关规则。无软删除或回收站机制，删除后不可恢复。 |

#### 3.X.8 异常与边界场景

| 异常场景 | 实际触发条件 | 处理逻辑 | 错误码 / 提示 | 数据影响 |
|---|---|---|---|---|
| 数据源不存在 | 登记时 `sourceId` 无匹配记录 | `DataSourceStore.find()` 返回空，抛出 404 | 404 Not Found | 无写入 |
| 物理表元数据读取失败 | 业务数据源连接超时、表不存在或权限不足 | `DatabaseInspector.columns()` 抛出 `InspectionException`，控制器未捕获则返回 500；`IllegalArgumentException` 返回 400 | 500 / 400 Invalid dataset metadata | 无写入 |
| 数据集名称重复 | 登记时 `name` 已存在 | 数据库唯一约束抛出 `DataIntegrityViolationException`（当前控制器未专门捕获，可能返回 500） | 500（待确认：应返回 409） | 无写入 |
| 刷新时已有字段变更 | 物理表字段类型或可空性与已登记不一致 | `DatasetStore.refreshFields()` 抛出 `IllegalStateException` | 409 Existing fields changed | 无写入 |
| 删除含引用的数据集 | 存在策略、数据对象等外键引用 | `DataIntegrityViolationException` 被捕获 | 409 Dataset has existing policies, reports or services | 无写入 |
| 策略配置时部门字段类型不合规 | 字段数据类型不匹配数值模式 | `DatasetPolicyStore.configure()` 抛出 `IllegalArgumentException` | 400 Department field must contain numeric department IDs | 无写入 |
| 策略配置时部门字段冲突 | 已有其他角色使用不同部门字段 | `configure()` 抛出 `IllegalStateException` | 409 Department field is used by other roles | 无写入 |
| 策略查看/撤销时数据集不存在 | `datasetId` 无匹配 | `listPolicies()`/`revoke()` 抛出 `IllegalArgumentException` | 404 Not Found | 无写入 |
| 可访问数据集解析时策略被并发撤销 | `resolve()` 在遍历中抛出 `SecurityException` | `accessible()` 捕获并跳过该数据集 | 无错误，静默跳过 | 无写入 |
| 字段数超过 1000 | 登记或策略配置时字段列表过大 | `DatasetStore.create()` 或 `configure()` 抛出 `IllegalArgumentException` | 400 Invalid dataset metadata / Invalid dataset policy | 无写入 |

#### 3.X.9 关联设计与验证

| 关联类型 | 编号 / 名称 | 说明 |
|---|---|---|
| 接口 | API-3029E745（GET `/api/datasets`）、API-64505743（POST `/api/datasets`）、API-87682C12（DELETE `/api/datasets/{id}`）、API-B21A30EF（POST `/api/datasets/{id}/refresh`） | 数据集 CRUD 接口，由 `DatasetController` 实现。 |
| 接口 | API-01F9334A（GET `/api/datasets/{id}/policies`）、API-5BB14317（POST `/api/datasets/{id}/policies`）、API-E4F8B492（DELETE `/api/datasets/{id}/policies/{roleId}`）、API-E4C60F1D（GET `/api/accessible-datasets`） | 策略管理和可访问列表接口，由 `DatasetQueryController` 实现。 |
| 数据表 | `datasets`、`dataset_fields`、`dataset_role_rules`、`dataset_role_fields`、`audit_events` | 数据集登记信息、字段快照、角色策略规则和字段授权，以及操作审计。 |
| 页面 | DataSources.vue（数据集标签页：列表、登记、刷新、删除、策略配置面板）；DataExplorer.vue（查询入口：加载可访问数据集列表） | 前端交互入口。 |

关键实现依据：`DatasetController`（`assets/DatasetController.java`）和 `DatasetQueryController`（`query/DatasetQueryController.java`）的控制器方法、`DatasetStore`（`assets/DatasetStore.java`）的 CRUD 和校验逻辑、`DatasetPolicyStore`（`query/DatasetPolicyStore.java`）的策略配置/解析/撤销逻辑、`PermissionCatalog` 中的权限路由映射、`V6__datasets.sql` 和 `V13__dataset_policies.sql` 的表结构定义。H2 自动测试已覆盖 `DatasetStoreTest`、`DatasetDeletionApiTest`、`DatasetRefreshApiTest`、`DatasetPolicyStoreTest` 和 `DatasetAccessTest`；目标数据库方言兼容性和名称唯一约束的错误处理待确认。
