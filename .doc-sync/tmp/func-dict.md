### 3.X 数据字典目录管理（FUNC-DICT）

#### 3.X.1 功能说明

| 项目 | 内容 |
|---|---|
| 功能描述 | 管理数据字典的目录树结构，支持创建目录、重命名目录、排序（含移动）和删除目录。 |
| 触发条件 | 用户在数据字典页面左侧目录面板发起目录操作。 |
| 前置条件 | 用户已登录，具备对应的字典目录操作权限。 |
| 执行角色及权限 | 查看 `datasource.dictionary.read`；创建 `datasource.dictionary.create`；排序 `datasource.dictionary.update`；重命名 `datasource.dictionary.update`；删除 `datasource.dictionary.delete`。 |
| 输入 | 创建和重命名：目录名称（及创建时的父目录编号）；排序：完整目录树的 id、parentId 和 sortOrder 列表；删除：目录编号。 |
| 输出 | 创建返回目录编号；列表返回目录树数组；排序和重命名成功返回空响应；删除成功返回空响应。 |
| 后置条件 | 目录树结构变更；控制器在成功操作后记录审计日志。 |

#### 3.X.2 输入与输出规则

| 参数 / 数据项 | 类型 | 必填 | 校验 / 默认值 | 含义 |
|---|---|---|---|---|
| `name` | string | 创建和重命名必填 | 去空格后 1–120 字符；不能包含 `/` | 目录名称 |
| `parentId` | long | 创建时可选 | 提供时父目录必须存在 | 父目录编号；为空表示根目录 |
| `items` | array | 排序必填 | 每项含 id（long）、parentId（long，可空）、sortOrder（int，≥0）；必须覆盖全部现有目录，不允许重复 id | 排序后的完整目录树 |
| `id`（路径参数） | long | 重命名和删除必填 | 目录必须存在 | 目标目录编号 |

#### 3.X.3 业务处理流程

目录管理包含四类操作：列出目录、创建目录、排序目录和重命名目录、删除目录。

- **列出目录**：直接查询 `dictionary_directories`，按 `sort_order` 和 `id` 升序返回全量目录树。
- **创建目录**：校验名称合法后，锁定目录树，检查父目录存在性和同级名称唯一性，插入新目录并返回编号。
- **排序目录**：锁定目录树，委托 `DirectorySorter` 校验完整性、环路和同级重名，再批量更新 `parent_id` 和 `sort_order`。
- **重命名目录**：校验名称合法后，锁定目录树，检查同级名称唯一性，更新名称。
- **删除目录**：锁定目录树，检查目录存在且无子目录和字典条目，执行删除。

```mermaid
flowchart TD
    A[用户发起目录操作] --> B{操作类型}
    B -->|列出| C[查询全部目录按排序返回]
    B -->|创建| D[校验名称并锁定目录树]
    D --> E{父目录存在且同级无重名?}
    E -->|是| F[插入目录并记录审计]
    E -->|否| G[返回参数错误]
    B -->|排序| H[锁定目录树并校验完整性]
    H --> I{无环路且无同级重名?}
    I -->|是| J[批量更新父目录和排序]
    I -->|否| K[返回冲突错误]
    J --> L[记录审计]
    B -->|重命名| M[校验名称并锁定目录树]
    M --> N{同级无重名?}
    N -->|是| O[更新名称并记录审计]
    N -->|否| G
    B -->|删除| P[锁定目录树并检查存在性]
    P --> Q{无子目录且无字典条目?}
    Q -->|是| R[删除目录并记录审计]
    Q -->|否| S[返回冲突错误]
    F --> T[返回结果]
    L --> T
    O --> T
    R --> T
    C --> T
```

| 步骤 | 执行主体 | 处理动作 | 条件 / 分支 | 输出或副作用 |
|---|---|---|---|---|
| 1 | 权限链 / 控制器 | 校验会话和对应字典目录权限 | 权限不足 | 拒绝请求 |
| 2 | 字典存储 | 列出：查询 `dictionary_directories` 按 `sort_order, id` 排序 | — | 返回目录列表 |
| 3 | 字典存储 | 创建：清理名称，锁定目录树，校验父目录存在和同级名称唯一 | 名称无效、父目录不存在或同级重名 | 返回参数错误 |
| 4 | 字典存储 | 创建通过：插入目录行，返回生成的编号 | — | `dictionary_directories` 新增一行 |
| 5 | 字典存储 | 排序：锁定目录树，委托 `DirectorySorter.sort` 校验完整性、环路和同级重名 | 数据不完整、产生环路或同级重名 | 返回参数错误或冲突错误 |
| 6 | 字典存储 | 排序通过：批量更新每行的 `parent_id` 和 `sort_order` | — | 目录树结构变更 |
| 7 | 字典存储 | 重命名：清理名称，锁定目录树，校验目录存在和同级名称唯一 | 目录不存在或同级重名 | 返回参数错误 |
| 8 | 字典存储 | 重命名通过：更新目录名称 | — | 目录名称变更 |
| 9 | 字典存储 | 删除：锁定目录树，检查目录存在且无子目录和字典条目 | 目录不存在、含子目录或含字典条目 | 返回参数错误或冲突错误 |
| 10 | 字典存储 | 删除通过：删除目录行 | — | `dictionary_directories` 删除一行 |
| 11 | 控制器 / 审计 | 写操作成功后记录审计；排序失败时记录失败审计 | 审计发生异常 | 应核对目录实际变更结果 |

#### 3.X.4 业务规则

| 规则编号 | 触发条件 | 判断逻辑 | 处理结果 |
|---|---|---|---|
| DICT-DIR-01 | 创建或重命名 | 名称去空格后为空或超过 120 字符 | 拒绝，返回"目录名称无效"。 |
| DICT-DIR-02 | 创建或重命名 | 名称包含 `/` 字符 | 拒绝，返回"目录名称不能包含 /"。 |
| DICT-DIR-03 | 创建 | 指定的父目录编号在 `dictionary_directories` 中不存在 | 拒绝，返回"父目录不存在"。 |
| DICT-DIR-04 | 创建或重命名 | 同一父目录下已存在同名目录（排除自身） | 拒绝，返回"同级目录名称已存在"。 |
| DICT-DIR-05 | 排序 | 请求的目录集合与数据库现有目录不完全一致 | 拒绝，返回"目录已发生变化，请刷新后重试"或"排序数据无效"。 |
| DICT-DIR-06 | 排序 | 移动后某目录的父目录链出现环路 | 拒绝，返回"目录不能移入自身子孙"。 |
| DICT-DIR-07 | 排序 | 移动后同一父目录下出现同名目录 | 拒绝，返回"目标目录中已有同名目录"。 |
| DICT-DIR-08 | 删除 | 目录下存在子目录或字典条目 | 拒绝，返回"目录包含子目录或字典，不能删除"。 |

#### 3.X.5 模块交互与时序

```mermaid
sequenceDiagram
    participant U as 数据字典页面
    participant C as DictionaryController
    participant S as DictionaryStore
    participant DS as DirectorySorter
    participant D as 平台数据库
    participant A as AuditLog

    U->>C: GET /api/dictionary/directories
    C->>S: directories()
    S->>D: SELECT ... ORDER BY sort_order, id
    D-->>S: 目录列表
    S-->>C: 目录列表
    C-->>U: 目录树 JSON

    U->>C: POST /api/dictionary/directories {name, parentId}
    C->>S: createDirectory(name, parentId)
    S->>D: SELECT ... FOR UPDATE（锁定目录树）
    S->>D: SELECT id FROM dictionary_directories WHERE id=? FOR UPDATE（校验父目录）
    S->>D: INSERT INTO dictionary_directories
    D-->>S: 生成编号
    S-->>C: 目录编号
    C->>A: audit.success("dictionary.directory.create")
    C-->>U: {id}

    U->>C: POST /api/dictionary/directories/sort {items}
    C->>S: sortDirectories(items)
    S->>D: SELECT ... FOR UPDATE（锁定目录树）
    S->>DS: sort(jdbc, "dictionary_directories", items)
    DS->>D: SELECT id, name FROM dictionary_directories FOR UPDATE
    DS->>D: 批量 UPDATE parent_id, sort_order
    DS-->>S: 完成
    S-->>C: 完成
    C->>A: audit.success("dictionary.directory.sort")
    C-->>U: 200

    U->>C: PUT /api/dictionary/directories/{id} {name}
    C->>S: renameDirectory(id, name)
    S->>D: SELECT ... FOR UPDATE（锁定目录树）
    S->>D: UPDATE dictionary_directories SET name=? WHERE id=?
    S-->>C: 完成
    C->>A: audit.success("dictionary.directory.update")
    C-->>U: 200

    U->>C: DELETE /api/dictionary/directories/{id}
    C->>S: deleteDirectory(id)
    S->>D: SELECT ... FOR UPDATE（锁定目录树）
    S->>D: SELECT COUNT(*) FROM dictionary_directories WHERE parent_id=?
    S->>D: SELECT COUNT(*) FROM dictionary_entries WHERE directory_id=?
    S->>D: DELETE FROM dictionary_directories WHERE id=?
    S-->>C: 完成
    C->>A: audit.success("dictionary.directory.delete")
    C-->>U: 200
```

所有写操作均通过 `lockDirectories()` 对 `platform_settings` 表中 `internal.organization.lock` 行执行 `SELECT ... FOR UPDATE` 获取目录锁。排序操作在锁内由 `DirectorySorter` 完成完整性校验和批量更新。控制器在存储调用返回后调用审计服务，审计与业务写入不在同一事务中。

#### 3.X.6 状态及流转

| 当前状态 | 触发事件 | 转移条件 | 目标状态 | 副作用 |
|---|---|---|---|---|
| 不存在 | 创建目录 | 名称合法、父目录存在且同级无重名 | 已存在 | 插入目录行并尝试记录成功审计。 |
| 已存在 | 重命名 | 名称合法且同级无重名 | 已存在（名称变更） | 更新名称并尝试记录成功审计。 |
| 已存在 | 排序 | 完整目录树校验通过（无环路、无同级重名） | 已存在（结构变更） | 批量更新 parent_id 和 sort_order 并尝试记录成功审计。 |
| 已存在 | 删除 | 无子目录且无字典条目 | 不存在 | 删除目录行并尝试记录成功审计。 |
| 任意 | 校验失败 | 名称无效、同级重名、环路或非空等 | 保持原状态 | 返回错误，不产生数据变更。 |

字典目录没有独立持久化状态枚举，状态机图不适用。

#### 3.X.7 数据访问与一致性

| 设计项 | 实际实现 |
|---|---|
| 读取 / 写入表 | 读取和写入 `dictionary_directories`；删除前检查 `dictionary_entries` 和子目录；锁机制读取 `platform_settings`。 |
| 事务边界与传播 | 创建、排序、重命名和删除均使用 `@Transactional`；锁在事务内通过 `SELECT ... FOR UPDATE` 获取。 |
| 并发控制 | 所有写操作先通过 `lockDirectories()` 对 `platform_settings.internal.organization.lock` 行加锁；排序时 `DirectorySorter` 再对 `dictionary_directories` 全表加行锁；同级名称唯一性在锁内校验。 |
| 幂等机制 | 创建同名目录返回错误；删除不存在的目录返回错误；排序要求完整目录树匹配，过期数据返回冲突。不属于幂等设计。 |
| 数据删除与恢复 | 目录删除为实际物理删除；未发现本功能的目录恢复接口；含子目录或条目时拒绝删除。 |

#### 3.X.8 异常与边界场景

| 异常场景 | 实际触发条件 | 处理逻辑 | 错误码 / 提示 | 数据影响 |
|---|---|---|---|---|
| 目录名称无效 | 名称去空格后为空、超过 120 字符或包含 `/` | 拒绝 | 400，"目录名称无效"或"目录名称不能包含 /" | 不产生变更 |
| 父目录不存在 | 创建时指定的 parentId 在数据库中不存在 | 拒绝 | 400，"父目录不存在" | 不产生变更 |
| 同级目录名称已存在 | 创建或重命名时同一父目录下已有同名目录 | 拒绝 | 400，"同级目录名称已存在" | 不产生变更 |
| 目录不存在 | 重命名或删除的目录编号在数据库中不存在 | 拒绝 | 400，"目录不存在" | 不产生变更 |
| 排序数据不完整 | 请求的目录集合与数据库现有目录不一致 | 拒绝 | 409，"目录已发生变化，请刷新后重试" | 不产生变更 |
| 排序产生环路 | 移动后某目录的父链形成环 | 拒绝 | 409，"目录不能移入自身子孙" | 不产生变更 |
| 排序后同级重名 | 移动后同一父目录下出现同名目录 | 拒绝 | 409，"目标目录中已有同名目录" | 不产生变更 |
| 目录非空 | 删除时目录下存在子目录或字典条目 | 拒绝 | 400，"目录包含子目录或字典，不能删除" | 不产生变更 |
| 审计失败 | 存储调用已返回后审计服务异常 | 异常向调用方传播 | 以接口实际异常处理为准 | 目录可能已变更，重试前应查询确认 |
| 排序失败审计 | 排序过程中 `DirectorySorter` 抛出异常 | 控制器捕获后记录失败审计再重新抛出 | 409，对应冲突消息 | 不产生变更（事务回滚） |

#### 3.X.9 关联设计与验证

| 关联类型 | 编号 / 名称 | 说明 |
|---|---|---|
| 接口 | API-DICT-01（列出目录）、API-DICT-03（创建目录）、API-F3A7CA78（排序目录）、API-DICT-04（重命名目录）、API-DICT-05（删除目录） | 目录管理五类操作对应接口，契约见接口设计说明书第 4.19–4.23 节。 |
| 数据表 | `dictionary_directories`、`dictionary_entries`、`platform_settings` | 目录树结构和外键约束；删除前检查条目和子目录；`platform_settings` 提供目录锁。 |
| 页面 | PAGE-DICT | 字典目录树面板，承载目录的创建、排序、重命名和删除操作。 |
| 测试 | `DictionaryStoreTest` | 覆盖目录创建、路径查找、非空删除拒绝、排序移动和环路拒绝等场景；排序权限映射断言已验证。 |

关键实现依据：`DictionaryController`（目录相关端点及异常处理）、`DictionaryStore.createDirectory`、`renameDirectory`、`deleteDirectory`、`sortDirectories`、`lockDirectories`、`checkName`；`DirectorySorter.sort`（完整性校验、环路检测和同级重名检测）；数据库迁移 `V39__data_dictionary.sql`（`dictionary_directories` 表结构及外键）。
