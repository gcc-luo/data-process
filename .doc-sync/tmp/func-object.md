### 3.X 数据对象基础管理（FUNC-OBJECT）

#### 3.X.1 功能说明

| 项目 | 内容 |
|---|---|
| 功能描述 | 提供数据对象目录的增删改查与排序，以及已登记数据对象的分页列表、详情查看、资料编辑、删除、CSV 导出、数据预览和数据集绑定等基础管理能力。 |
| 触发条件 | 用户在"数据对象"页面进行目录浏览、对象查询、查看详情、编辑资料、删除登记、导出数据、预览数据或绑定数据集操作。 |
| 前置条件 | 平台已配置至少一个数据源；目录树已初始化（可为空树）。 |
| 执行角色及权限 | 目录操作分别需要 `datasource.object_directory.read`、`create`、`update`、`delete`；对象列表与详情需要 `datasource.object.read`；编辑需要 `datasource.object.update`；删除需要 `datasource.object.delete`；导出需要 `datasource.object.export`；预览需要 `datasource.object.preview`；数据集绑定需要 `datasource.dataset.manage_policy`。 |
| 输入 | 目录名称、排序信息、对象查询条件（目录编号、表名、中文名）、分页参数、编辑表单（目录、名称、描述、版本）、预览筛选条件、数据集编号。 |
| 输出 | 目录列表、分页对象列表（含总数）、对象详情（含字段列表）、CSV 文件、预览数据页、操作结果。 |
| 后置条件 | 目录增删改排序后目录树更新；对象编辑后版本号递增；删除后对象及字段快照从平台库移除（物理表保留）；导出与预览为只读操作无持久化副作用。 |

#### 3.X.2 输入与输出规则

| 参数 / 数据项 | 类型 | 必填 | 校验 / 默认值 | 含义 |
|---|---|---|---|---|
| `name`（目录） | string | 是 | 去空格后 1–120 字符，不含 `/` | 目录显示名称 |
| `parentId`（目录） | long | 否 | null 表示根目录；非空时父目录必须存在 | 目录层级关系 |
| `items`（排序） | array | 是 | 每项含 `id`、`parentId`、`sortOrder` | 排序后的完整目录列表 |
| `directoryId` | long | 否 | 若提供则目录必须存在；查询时递归包含所有子孙目录 | 列表过滤条件 |
| `table` | string | 否 | 不超过 200 字符；模糊匹配 `table_name`（大小写不敏感） | 按物理表名搜索 |
| `name`（对象） | string | 否 | 不超过 200 字符；模糊匹配 `display_name`（大小写不敏感） | 按对象中文名搜索 |
| `page` / `size` | int | 否 | `page` 默认 1，范围 1–100000；`size` 默认 10，范围 1–100 | 分页参数 |
| `directoryId` / `name` / `description` / `version`（编辑） | long / string / string / long | 是 | 名称去空格后 1–200 字符；描述去空格后最多 1000 字符；版本必须与当前一致 | 乐观锁更新对象资料 |
| `datasetId`（绑定） | Long | 否 | null 表示解除绑定；非空时数据集必须存在且物理身份一致 | 关联预览数据集 |
| `filters`（预览） | JSON 数组 | 否 | 每项含 `field`、`operator`、`value`；operator 取值 CONTAINS / STARTS_WITH / EQ / NE / GT / GTE / LT / LTE / IS_NULL / NOT_NULL | 预览数据筛选条件 |
| 目录列表响应 | array | — | 每项含 `id`、`parentId`、`name`、`sortOrder` | 全量目录树 |
| 分页响应 | object | — | `rows`（对象列表）和 `total`（总数） | 当前页数据与总数 |
| 详情响应 | object | — | `object`（对象信息）和 `fields`（字段列表） | 对象完整信息 |
| CSV 导出响应 | text/csv | — | UTF-8 BOM；最多 10000 个对象且最多 10000 行字段 | 对象与字段元数据导出 |
| 预览响应 | object | — | `rows`、`total`、`page`、`size` | 物理表数据分页预览 |

#### 3.X.3 业务处理流程

FUNC-OBJECT 涵盖以下主要子流程：目录管理、对象列表查询、对象详情查看、对象编辑、对象删除、CSV 导出、数据预览和数据集绑定。

##### 目录管理流程

```mermaid
flowchart TD
    A1[用户发起目录操作] --> A2{操作类型}
    A2 -->|新增| A3[校验名称合法性与同级唯一性]
    A3 --> A4[事务内插入目录记录]
    A2 -->|重命名| A5[校验名称合法性与同级唯一性]
    A5 --> A6[事务内更新目录名称]
    A2 -->|排序| A7[事务内锁定目录表并批量更新排序]
    A2 -->|删除| A8[检查目录是否存在]
    A8 --> A9{包含子目录或对象?}
    A9 -->|是| A10[拒绝删除]
    A9 -->|否| A11[事务内删除目录记录]
    A4 --> A12[返回结果并刷新目录树]
    A6 --> A12
    A7 --> A12
    A11 --> A12
```

| 步骤 | 执行主体 | 处理动作 | 条件 / 分支 | 输出或副作用 |
|---|---|---|---|---|
| 1 | 控制器 | 接收目录操作请求，调用 `ObjectStore` 对应方法 | 操作类型为新增、重命名、排序或删除 | 进入对应分支 |
| 2 | 对象存储 | 校验名称（1–120 字符、不含 `/`）、同级唯一性 | 名称无效或重复 | 抛出 `IllegalArgumentException`，返回 400 |
| 3 | 对象存储 | 事务内锁定 `platform_settings` 的 organization lock 行，执行目录写入 | 目录不存在或包含子节点/对象 | 抛出异常或成功写入 |
| 4 | 控制器与审计 | 成功时记录成功审计，失败时记录失败审计 | 成功或失败 | 返回结果或错误信息 |

##### 对象列表与详情查询流程

```mermaid
flowchart TD
    B1[用户查询或浏览对象列表] --> B2[校验分页参数]
    B2 --> B3{指定目录?}
    B3 -->|是| B4[递归收集目标目录及所有子孙目录 ID]
    B3 -->|否| B5[不加目录过滤]
    B4 --> B6[拼接表名和中文名模糊查询条件]
    B5 --> B6
    B6 --> B7[执行 COUNT 查询获取总数]
    B7 --> B8[执行分页查询返回对象列表]
    B8 --> B9[返回 rows 和 total]
    B9 --> B10{用户查看详情?}
    B10 -->|是| B11[按 ID 查询对象及字段列表]
    B10 -->|否| B12[结束]
    B11 --> B13[返回对象信息与字段快照]
```

| 步骤 | 执行主体 | 处理动作 | 条件 / 分支 | 输出或副作用 |
|---|---|---|---|---|
| 1 | 控制器 | 接收分页参数，校验 `page` 1–100000、`size` 1–100 | 参数无效 | 返回 400 |
| 2 | 对象存储 | 若指定 `directoryId`，递归展开所有子孙目录 ID 集合 | 目录不存在 | 返回 400 |
| 3 | 对象存储 | 拼接 `table_name` 和 `display_name` 的 LIKE 条件（转义特殊字符） | 查询条件超过 200 字符 | 返回 400 |
| 4 | 对象存储 | 执行 `SELECT COUNT(*)` 和分页 `SELECT`，按 `id DESC` 排序 | 正常 | 返回分页结果 |
| 5 | 控制器 | 详情查询时按 ID 加载对象及字段列表 | 对象不存在 | 返回 400 |

##### 对象编辑流程

```mermaid
flowchart TD
    C1[用户提交编辑表单] --> C2[校验名称与描述长度]
    C2 --> C3[事务内锁定目标目录]
    C3 --> C4[带版本条件 UPDATE]
    C4 --> C5{更新行数 = 1?}
    C5 -->|是| C6[版本号递增，时间戳更新]
    C5 -->|否| C7[抛出并发冲突异常]
```

| 步骤 | 执行主体 | 处理动作 | 条件 / 分支 | 输出或副作用 |
|---|---|---|---|---|
| 1 | 控制器 | 接收 `UpdateInput`，校验名称 1–200 字符、描述最多 1000 字符 | 校验失败 | 返回 400 |
| 2 | 对象存储 | 事务内锁定目标目录行，验证目录存在 | 目录不存在 | 返回 400 |
| 3 | 对象存储 | 执行 `UPDATE ... WHERE id=? AND version=?` | 版本不匹配 | 返回 409（`IllegalStateException`） |
| 4 | 控制器与审计 | 成功时记录审计 | — | 返回 200 |

##### 对象删除流程

```mermaid
flowchart TD
    D1[用户请求删除对象] --> D2[事务内锁定对象行]
    D2 --> D3{对象存在?}
    D3 -->|否| D4[返回 400]
    D3 -->|是| D5{已关联数据集?}
    D5 -->|是| D6[返回 409 提示先解除关联]
    D5 -->|否| D7{存在待处理结构操作?}
    D7 -->|是| D8[返回 409 提示先处理操作]
    D7 -->|否| D9[清除关联操作引用、删除草稿、字段和对象记录]
```

| 步骤 | 执行主体 | 处理动作 | 条件 / 分支 | 输出或副作用 |
|---|---|---|---|---|
| 1 | 对象存储 | 事务内 `SELECT ... FOR UPDATE` 锁定对象行 | 对象不存在 | 返回 400 |
| 2 | 对象存储 | 检查 `dataset_id` 是否非空 | 已关联数据集 | 返回 409 |
| 3 | 对象存储 | 检查 `data_object_operations` 中是否有 `active_identity IS NOT NULL` 的记录 | 存在活跃操作 | 返回 409 |
| 4 | 对象存储 | 将相关操作的 `object_id` 置空，删除草稿、字段和对象记录 | 正常 | 对象从平台库移除，物理表保留 |

##### CSV 导出流程

```mermaid
flowchart TD
    E1[用户点击导出] --> E2[以当前筛选条件查询第 1 页]
    E2 --> E3{总数超过 10000?}
    E3 -->|是| E4[拒绝导出]
    E3 -->|否| E5[逐页遍历对象]
    E5 --> E6[对每个对象查询字段列表]
    E6 --> E7{已导出字段超过 10000?}
    E7 -->|是| E8[拒绝导出]
    E7 -->|否| E9[拼接 CSV 行]
    E9 --> E10{还有对象?}
    E10 -->|是| E5
    E10 -->|否| E11[返回 CSV 文件]
```

| 步骤 | 执行主体 | 处理动作 | 条件 / 分支 | 输出或副作用 |
|---|---|---|---|---|
| 1 | 控制器 | 接收导出请求，复用分页查询获取总数 | 总数超过 10000 | 返回 400 |
| 2 | 控制器 | 逐页查询对象，对每个对象查询字段并拼接 CSV 行 | 字段累计超过 10000 | 返回 400 |
| 3 | 控制器 | CSV 值处理：空值转空串、首字符为 `=+-@\t\r` 时加前缀 `'`、双引号转义 | 正常 | 返回 `text/csv` 响应 |

##### 数据预览流程

```mermaid
flowchart TD
    F1[用户打开预览] --> F2[加载对象详情和字段列表]
    F2 --> F3[通过数据源连接获取 JDBC 连接]
    F3 --> F4[设置只读模式]
    F4 --> F5[构建标识符引用和表限定名]
    F5 --> F6{有筛选条件?}
    F6 -->|是| F7[构建 WHERE 子句]
    F6 -->|否| F8[无 WHERE]
    F7 --> F9[执行 COUNT 查询]
    F8 --> F9
    F9 --> F10[执行分页查询，超时 30 秒]
    F10 --> F11[返回预览数据页]
```

| 步骤 | 执行主体 | 处理动作 | 条件 / 分支 | 输出或副作用 |
|---|---|---|---|---|
| 1 | 控制器 | 检查 `datasource.object.preview` 权限，解析筛选条件 JSON | 权限不足或 JSON 无效 | 返回 403 或 400 |
| 2 | 预览服务 | 通过 `ExecutionDataSourceProvider` 获取数据源连接 | 连接失败 | 返回 502 |
| 3 | 预览服务 | 设置 `connection.setReadOnly(true)`，构建带标识符引用的 SQL | 数据库不支持引用符号 | 抛出异常 |
| 4 | 预览服务 | 执行 COUNT 和分页查询，查询超时 30 秒 | 查询超时或失败 | 返回错误 |

##### 数据集绑定流程

```mermaid
flowchart TD
    G1[用户绑定或解除数据集] --> G2[事务内锁定对象行]
    G2 --> G3{datasetId 为 null?}
    G3 -->|是| G4[直接解除绑定]
    G3 -->|否| G5[查询数据集物理身份]
    G5 --> G6{数据集存在?}
    G6 -->|否| G7[返回 400]
    G6 -->|是| G8{物理身份一致?}
    G8 -->|否| G9[返回 400 提示身份不匹配]
    G8 -->|是| G10[更新 dataset_id 并递增版本]
```

| 步骤 | 执行主体 | 处理动作 | 条件 / 分支 | 输出或副作用 |
|---|---|---|---|---|
| 1 | 控制器 | 检查 `datasource.dataset.manage_policy` 权限 | 权限不足 | 返回 403 |
| 2 | 对象存储 | 事务内锁定对象行，验证对象存在 | 对象不存在 | 返回 400 |
| 3 | 对象存储 | 非空绑定时校验数据集的物理身份（sourceId、catalog、schema、table）与对象一致 | 身份不匹配 | 返回 400 |
| 4 | 对象存储 | 更新 `dataset_id`，版本号递增，时间戳更新 | 正常 | 绑定关系持久化 |

#### 3.X.4 业务规则

| 规则编号 | 触发条件 | 判断逻辑 | 处理结果 |
|---|---|---|---|
| OBJ-01 | 目录新增或重命名 | 名称去空格后为空、超过 120 字符或包含 `/` | 拒绝操作，返回"目录名称无效"。 |
| OBJ-02 | 目录新增或重命名 | 同级（相同 `parentId`）下已存在同名目录 | 拒绝操作，返回"同级目录名称已存在"。 |
| OBJ-03 | 目录删除 | 目录下存在子目录或已登记数据对象 | 拒绝删除，返回"目录包含子目录或数据对象，不能删除"。 |
| OBJ-04 | 目录排序 | 排序后同级出现重复名称 | 拒绝排序，事务回滚。 |
| OBJ-05 | 对象列表分页 | `page` < 1 或 > 100000，`size` < 1 或 > 100 | 拒绝请求，返回"分页参数无效"。 |
| OBJ-06 | 对象列表按目录筛选 | 指定 `directoryId` 后递归展开该目录及所有子孙目录 | 查询范围包含目标目录及其全部后代。 |
| OBJ-07 | 对象编辑 | 提交的 `version` 与数据库当前版本不一致 | 拒绝更新，返回"对象不存在或已被修改，请刷新后重试"。 |
| OBJ-08 | 对象删除 | 对象已关联数据集（`dataset_id` 非空） | 拒绝删除，返回"对象已关联数据集，请先解除关联"。 |
| OBJ-09 | 对象删除 | 对象存在 `data_object_operations` 中 `active_identity IS NOT NULL` 的记录 | 拒绝删除，返回"对象存在待处理的结构操作，不能删除"。 |
| OBJ-10 | CSV 导出 | 对象总数超过 10000 或字段累计超过 10000 | 拒绝导出，返回"导出最多支持 10000 条对象/字段"。 |
| OBJ-11 | 数据预览 | 查询超时超过 30 秒 | 查询中断，返回错误。 |
| OBJ-12 | 数据集绑定 | 数据集的物理身份（sourceId、catalog、schema、table）与对象不一致 | 拒绝绑定，返回"数据集必须关联相同的物理对象"。 |
| OBJ-13 | CSV 值处理 | 字段值首字符为 `=`、`+`、`-`、`@`、`\t` 或 `\r` | 在值前添加单引号防止 CSV 注入。 |

#### 3.X.5 模块交互与时序

```mermaid
sequenceDiagram
    participant U as 用户页面
    participant C as ObjectController
    participant S as ObjectStore
    participant P as ObjectPreviewService
    participant DB as 平台数据库
    participant X as 外部数据源

    rect rgb(240,248,255)
    Note over U,DB: 目录管理
    U->>C: GET/POST/PUT/DELETE /api/object-directories
    C->>S: directories / createDirectory / renameDirectory / deleteDirectory / sortDirectories
    S->>DB: 锁定 organization lock 行，读写 object_directories
    DB-->>S: 结果
    S-->>C: 目录列表或操作结果
    C-->>U: 响应
    end

    rect rgb(255,248,240)
    Note over U,DB: 对象列表与详情
    U->>C: GET /api/data-objects?page=&size=&directoryId=&table=&name=
    C->>S: page(directoryId, table, name, page, size)
    S->>DB: 递归展开目录 ID，执行 COUNT + SELECT
    DB-->>S: 分页结果
    S-->>C: Page(rows, total)
    C-->>U: 分页 JSON
    U->>C: GET /api/data-objects/{id}
    C->>S: find(id) + fields(id)
    S->>DB: SELECT data_objects + SELECT data_object_fields
    DB-->>S: 对象与字段
    S-->>C: Detail(object, fields)
    C-->>U: 详情 JSON
    end

    rect rgb(240,255,240)
    Note over U,X: 数据预览
    U->>C: GET /api/data-objects/{id}/preview?filters=&page=&size=
    C->>P: preview(userId, objectId, fields, page, size, filters)
    P->>X: JDBC 只读连接，SELECT COUNT + SELECT LIMIT OFFSET
    X-->>P: 数据行
    P-->>C: PreviewPage(rows, total, page, size)
    C-->>U: 预览 JSON
    end

    rect rgb(255,240,255)
    Note over U,DB: 编辑与删除
    U->>C: PUT /api/data-objects/{id}
    C->>S: update(id, directoryId, name, description, version)
    S->>DB: UPDATE WHERE id=? AND version=?
    DB-->>S: 更新行数
    S-->>C: 成功或并发冲突
    C-->>U: 200 或 409
    U->>C: DELETE /api/data-objects/{id}
    C->>S: delete(id)
    S->>DB: 锁定对象，检查关联，删除字段和对象
    DB-->>S: 完成
    S-->>C: 成功或约束冲突
    C-->>U: 200 或 409
    end
```

目录管理操作通过 `platform_settings` 的 organization lock 行实现跨请求串行化，防止并发目录操作导致同级名称重复。对象编辑使用乐观锁（`version` 字段）检测并发修改。数据预览直接通过外部数据源 JDBC 连接查询，不经过平台数据库。

#### 3.X.6 状态及流转

FUNC-OBJECT 管理的核心实体（目录和数据对象登记记录）不包含独立的状态机。数据对象记录本身只有"已登记"一种存在状态，其生命周期为：登记 → 查看/编辑/预览 → 删除。编辑通过版本号实现乐观并发控制，不涉及状态转移。

以下表格描述对象记录的存在性变化：

| 当前状态 | 触发事件 | 转移条件 | 目标状态 | 副作用 |
|---|---|---|---|---|
| 不存在 | 登记（由 FUNC-OBJECT-REGISTER 完成） | 物理身份有效且未重复 | 已登记 | 插入 `data_objects` 和 `data_object_fields` |
| 已登记 | 编辑资料 | 版本号匹配 | 已登记（version+1） | 更新 `display_name`、`description`、`directory_id` |
| 已登记 | 绑定数据集 | 数据集物理身份一致 | 已登记（dataset_id 已设置） | 更新 `dataset_id` 和 `version` |
| 已登记 | 解除数据集绑定 | — | 已登记（dataset_id 为 null） | 清除 `dataset_id`，`version` 递增 |
| 已登记 | 删除 | 无数据集关联且无活跃结构操作 | 不存在 | 删除对象、字段、草稿记录；清除操作引用 |

状态机图不适用——对象记录没有多态业务状态，仅有存在性变化。

#### 3.X.7 数据访问与一致性

| 设计项 | 实际实现 |
|---|---|
| 读取 / 写入表 | 读取：`object_directories`、`data_objects`、`data_object_fields`、`data_object_drafts`、`data_object_operations`、`data_sources`、`datasets`、`platform_settings`；写入：`object_directories`（增删改排序）、`data_objects`（编辑、删除、绑定）、`data_object_fields`（删除）、`data_object_drafts`（删除）、`data_object_operations`（清除引用）。预览时读取外部数据源物理表。 |
| 事务边界与传播 | 目录创建、重命名、删除、排序使用 `@Transactional` 平台库事务；对象编辑、删除、数据集绑定使用 `@Transactional` 平台库事务；列表查询、详情查询、导出和预览为只读操作，无显式事务声明。 |
| 并发控制 | 目录操作通过 `SELECT ... FROM platform_settings WHERE setting_key='internal.organization.lock' FOR UPDATE` 实现互斥；对象编辑使用 `version` 字段乐观锁（`WHERE id=? AND version=?`）；对象删除使用 `SELECT ... FOR UPDATE` 锁定对象行。 |
| 幂等机制 | 目录创建无幂等保护（同名检查防重复但非幂等）；对象编辑为乐观锁，重复提交版本不匹配会失败；对象删除为幂等（不存在时返回错误而非成功）。 |
| 数据删除与恢复 | 对象删除为物理删除（`DELETE FROM data_objects`、`data_object_fields`、`data_object_drafts`），不可恢复；外部物理表不受影响；目录删除要求无子节点和对象。 |

#### 3.X.8 异常与边界场景

| 异常场景 | 实际触发条件 | 处理逻辑 | 错误码 / 提示 | 数据影响 |
|---|---|---|---|---|
| 目录名称无效 | 名称为空、超过 120 字符或包含 `/` | 拒绝操作 | 400：目录名称无效 | 无写入 |
| 同级目录重名 | 同一父目录下已存在同名目录 | 拒绝操作 | 400：同级目录名称已存在 | 无写入 |
| 删除非空目录 | 目录下有子目录或已登记对象 | 拒绝删除 | 409：目录包含子目录或数据对象，不能删除 | 无删除 |
| 排序导致同级重名 | 排序后同一父目录下出现重复名称 | 事务回滚 | 409（`IllegalStateException`） | 无变更 |
| 分页参数越界 | `page` < 1 或 > 100000，`size` < 1 或 > 100 | 拒绝请求 | 400：分页参数无效 | 无查询 |
| 查询条件过长 | `table` 或 `name` 超过 200 字符 | 拒绝请求 | 400：查询条件过长 | 无查询 |
| 编辑版本冲突 | 提交的 `version` 与数据库不一致 | 拒绝更新 | 409：对象不存在或已被修改，请刷新后重试 | 无写入 |
| 删除已关联数据集的对象 | `dataset_id` 非空 | 拒绝删除 | 409：对象已关联数据集，请先解除关联 | 无删除 |
| 删除有活跃操作的对象 | `data_object_operations` 中存在 `active_identity IS NOT NULL` | 拒绝删除 | 409：对象存在待处理的结构操作，不能删除 | 无删除 |
| 导出超限 | 对象超过 10000 或字段累计超过 10000 | 拒绝导出 | 400：导出最多支持 10000 条对象/字段 | 无导出 |
| 预览连接失败 | 外部数据源不可达或认证失败 | 返回网关错误 | 502：无法预览数据 | 无查询 |
| 预览查询超时 | SQL 执行超过 30 秒 | 查询中断 | 返回错误 | 无数据变更 |
| 数据集身份不匹配 | 数据集的 sourceId/catalog/schema/table 与对象不一致 | 拒绝绑定 | 400：数据集必须关联相同的物理对象 | 无写入 |
| 预览权限不足 | 用户无 `datasource.object.preview` 权限或无数据权限配置 | 拒绝预览 | 403：未配置数据权限或无权预览 | 无查询 |

#### 3.X.9 关联设计与验证

| 关联类型 | 编号 / 名称 | 说明 |
|---|---|---|
| 接口 | API-704BD08C、API-F6B059FE、API-5489F665、API-3985A3C8、API-C1331EA8（目录）；API-05245649、API-95EFA5E1、API-594BFA7E、API-BC4E598C、API-7F93B7F6、API-21A50616、API-3635CBBA（对象） | 覆盖目录 CRUD、对象列表、详情、编辑、删除、绑定、预览和导出。 |
| 数据表 | `object_directories`、`data_objects`、`data_object_fields`、`data_object_drafts`、`data_object_operations`、`data_sources`、`datasets`、`platform_settings` | 目录树、对象登记、字段快照、草稿、结构操作、数据源引用、数据集绑定和并发锁。 |
| 页面 | PAGE-OBJECT（`/assets/objects`） | 数据对象管理主页面，包含目录树、对象列表、详情弹窗、编辑弹窗、预览弹窗和待处理操作弹窗。 |
| 测试 | `ObjectStoreTest`（目录管理、注册与分页、排序） | 后端 H2 自动测试覆盖目录 CRUD、同级重名防护、非空目录删除拒绝、分页递归和排序唯一性校验；预览、导出和绑定场景待补专项测试。 |

关键实现依据：`ObjectController`（路由与权限检查）、`ObjectStore`（目录与对象持久化、乐观锁、删除约束）、`ObjectPreviewService`（外部数据源只读预览）、`ObjectMetadata`（物理元数据发现，仅登记和预览间接依赖）。
