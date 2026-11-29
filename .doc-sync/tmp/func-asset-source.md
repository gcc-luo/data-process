### 3.X 数据源与驱动（FUNC-ASSET-SOURCE）

#### 3.X.1 功能说明

| 项目 | 内容 |
|---|---|
| 功能描述 | 管理外部数据库连接配置及 JDBC 驱动，提供连接登记、修改、删除、连接测试、物理表与字段发现，以及为任务执行提供运行时数据源连接。 |
| 触发条件 | 用户在数据源管理页面执行列表查询、新增、修改、删除、连接测试、表/字段浏览，或任务执行时按编号获取连接。 |
| 前置条件 | 已登录并具备对应权限（`datasource.source.read`、`datasource.source.create`、`datasource.source.update`、`datasource.source.delete`、`datasource.source.test`）；数据库连接档案和驱动已在注册表中可用。 |
| 执行角色及权限 | 数据源 CRUD 和测试由不同权限码控制；执行阶段由 `ExecutionDataSourceProvider` 内部使用，不直接暴露给用户。 |
| 输入 | 连接配置（名称、档案、主机、端口、数据库、用户名、密码、可选驱动和选项）；删除和测试时仅需数据源编号；表和字段发现需 catalog/schema/table 参数。 |
| 输出 | 数据源列表（不含密码）、新增返回编号和名称、修改和删除返回 204、测试返回 `{connected, error?}`、表/字段返回元数据数组、连接档案列表返回注册表视图。 |
| 后置条件 | 新增和修改写入加密密码至 `data_sources`；删除在确认无任务版本引用后移除记录；测试和发现会真实连接目标数据库；审计记录写入成功操作。 |

#### 3.X.2 输入与输出规则

| 参数 / 数据项 | 类型 | 必填 | 校验 / 默认值 | 含义 |
|---|---|---|---|---|
| `name` | string | 是 | 非空，1–120 字符 | 数据源名称，数据库唯一约束 |
| `profileId` | string | 是 | 匹配 `[A-Z0-9]+:[A-Za-z0-9.+_-]{1,40}`，须由 `DatabaseProfileRegistry` 识别 | 数据库连接档案标识 |
| `host` | string | 是 | 1–253 位字母、数字、点、连字符 | 数据库服务器地址 |
| `port` | integer | 是 | 1–65535 | 数据库端口 |
| `database` | string | 是 | 1–128 位字母、数字、下划线、`$`、点、连字符 | 数据库名或服务名 |
| `username` | string | 是 | 非空，最多 128 字符 | 数据库连接账号 |
| `password` | string / null | 是（新增）；修改可传 null 保留旧密码 | 新增不可为空且不可为空字符串；修改传 null 保留原密文，空字符串视为无效 | 数据库访问凭据，服务端加密存储 |
| `driverId` | long / null | 否 | null 时按档案选择默认驱动；提供时须为正数且通过驱动校验 | 可选 JDBC 驱动编号 |
| `options` | object / null | 否 | null 视为空对象；键值受档案 `extraParams` 白名单和类型约束 | 连接高级参数 |
| `id`（路径） | long | 是（修改、删除、测试、发现） | 须为已存在的数据源编号 | 数据源编号 |
| `catalog`、`schema`（查询） | string | 否 | null 时按连接默认范围；MySQL 限制在当前数据库 | 元数据发现范围 |
| `table`（字段发现查询） | string | 是 | 非空 | 目标物理表名 |
| 列表响应 `[]` | array | — | 不含密码字段；`profileName` 由注册表解析，未知档案回退为 `profileId` | 数据源列表 |
| 测试响应 `{connected, error?}` | object | — | `connected=false` 时 `error` 提供脱敏错误信息 | 连接测试结果 |

#### 3.X.3 业务处理流程

数据源管理包含多个子操作，以下按主要操作分别描述。

**新增数据源**

```mermaid
flowchart TD
    A[用户提交连接配置] --> B[控制器构造 DataSourceDefinition]
    B --> C{定义校验通过?}
    C -->|否| D[返回 400]
    C -->|是| E[ConnectionFactory.validate 校验档案、驱动和选项]
    E --> F{校验通过?}
    F -->|否| D
    F -->|是| G[DataSourceStore.create 加密密码并插入 data_sources]
    G --> H[记录成功审计]
    H --> I[事务提交，返回 201 及编号和名称]
```

**修改数据源**

```mermaid
flowchart TD
    A[用户提交修改配置] --> B[控制器构造 DataSourceDefinition]
    B --> C{定义校验通过?}
    C -->|否| D[返回 400]
    C -->|是| E[ConnectionFactory.validate]
    E --> F{校验通过?}
    F -->|否| D
    F -->|是| G{password 是否为 null?}
    G -->|null| H[更新配置字段，保留原 password_cipher]
    G -->|非 null| I[加密新密码并更新全部字段]
    H --> J[store.update 返回是否命中]
    I --> J
    J --> K{命中?}
    K -->|否| L[返回 404]
    K -->|是| M[记录修改审计，返回 204]
```

**删除数据源（单个 / 批量）**

```mermaid
flowchart TD
    A[请求删除] --> B[lockSources 锁定数据源行 FOR UPDATE]
    B --> C{数据源存在?}
    C -->|否| D[单个返回 404；批量标记 NOT_FOUND]
    C -->|是| E[扫描 processing_task_versions 的 ORCH 配置 JSON]
    E --> F{存在引用或无法安全核验?}
    F -->|是| G[抛出 IllegalStateException；单个返回 409；批量标记 REFERENCED]
    F -->|否| H[DELETE FROM data_sources WHERE id=?]
    H --> I[记录成功审计]
    I --> J[单个返回 204；批量返回 deleted 和 failed 数组]
```

**连接测试（已登记 / 未保存草稿）**

```mermaid
flowchart TD
    A[测试请求] --> B{已登记测试?}
    B -->|是| C[store.find 获取定义 + passwordForExecution 解密密码]
    B -->|否| D{密码为空且有 id?}
    D -->|是| E[复用 store.passwordForExecution 解密旧密码]
    D -->|否| F[使用请求中的密码]
    C --> G[DatabaseInspector.probe 真实连接目标库]
    E --> G
    F --> G
    G --> H{连接成功?}
    H -->|是| I[返回 connected=true]
    H -->|否| J[返回 connected=false 及脱敏 error]
```

| 步骤 | 执行主体 | 处理动作 | 条件 / 分支 | 输出或副作用 |
|---|---|---|---|---|
| 1 | 控制器 | 接收请求，构造 `DataSourceDefinition` 并校验字段 | 字段不合法 | 返回 400 |
| 2 | `ConnectionFactory` | 解析档案、校验定义、验证选项白名单、解析驱动 | 档案未知、驱动不匹配或选项非法 | 返回 400 |
| 3 | `DataSourceStore` | 加密密码（AES-256-GCM），INSERT/UPDATE `data_sources` | 密码为空或数据库异常 | 事务回滚，不返回成功 |
| 4 | `AuditLog` | 在事务内记录成功审计 | — | 审计记录写入 |
| 5 | 控制器 | 事务提交后返回响应 | — | 201 / 204 / 404 / 409 |
| 6（删除） | `DataSourceStore.deleteUnused` | 锁定行、扫描任务版本 JSON 引用、删除 | 存在引用或无法核验 | 409 或批量标记 REFERENCED |
| 7（测试） | `DatabaseInspector.probe` | 真实 JDBC 连接目标库，`connection.isValid(5)` | 连接失败 | 返回 `{connected:false, error:...}`，密码脱敏 |
| 8（发现） | `DatabaseInspector.tables/columns` | 通过 JDBC `DatabaseMetaData` 读取表/字段，上限 1000 条 | MySQL 限制在当前数据库范围；身份不一致抛异常 | 返回元数据数组或 InspectionException |

#### 3.X.4 业务规则

| 规则编号 | 触发条件 | 判断逻辑 | 处理结果 |
|---|---|---|---|
| SOURCE-01 | 新增或修改 | `DataSourceDefinition` 构造器校验 name（非空，≤120）、profileId（正则匹配）、host（1–253 合法字符）、port（1–65535）、database（1–128 合法字符）、username（非空，≤128）、driverId（null 或 ≥1）；options 为 null 时视为空 Map | 不合法抛 `IllegalArgumentException`，控制器返回 400 |
| SOURCE-02 | 新增或修改 | `ConnectionFactory.validate` 解析 profileId 对应的 `DatabaseProfile`，调用 `profile.validate(definition)`，过滤 `extraFields` 键后对剩余 options 做 `ProfileParams.validate`，再由 `DriverStore.resolveForProfile` 校验驱动 | 档案未知、驱动不匹配或选项非法时拒绝 |
| SOURCE-03 | 新增 | `DataSourceStore.create` 要求 password 非空非空字符串；加密后存入 `password_cipher` | 密码为空返回 `IllegalArgumentException` → 400 |
| SOURCE-04 | 修改 | password 为 null 时保留原 `password_cipher` 不更新；password 为空字符串视为无效 | 空字符串抛 `IllegalArgumentException` → 400 |
| SOURCE-05 | 删除 | `deleteUnused` 先 `SELECT ... FOR UPDATE` 锁定数据源行，再遍历全部 `processing_task_versions`（仅 ORCH 类型）解析 JSON 检查 `nodes[].config.sourceId` | 存在引用或 JSON 解析失败或任务类型非 ORCH 时抛 `IllegalStateException` → 409 |
| SOURCE-06 | 列表查询 | 响应 DTO 不包含 `password_cipher`；`profileName` 由注册表解析，未知档案回退为 `profileId` 原值 | 密码不泄露给前端 |
| SOURCE-07 | 连接测试 | `DatabaseInspector.probe` 真实连接目标数据库，错误信息中密码被 `sanitize` 替换为 `******` | 密码不出现在错误响应中 |
| SOURCE-08 | 元数据发现 | 表和字段发现上限 1000 条；MySQL 限制在连接配置的当前数据库（catalog）范围；身份不一致抛 `SQLException` | 超限或越界返回 InspectionException（HTTP 500） |
| SOURCE-09 | 批量删除 | 请求 ids 须为 1–100 个正整数，去重后逐项处理；同一事务内执行 | 空/超量/含无效编号返回 400，不进入逐项删除 |
| SOURCE-10 | 执行阶段取连接 | `ExecutionDataSourceProvider.get` 从 store 加载定义并解密密码，返回 `AbstractDataSource` 匿名实现 | 运行时连接不经过控制器鉴权，由调用方（Camel 执行器）保证已授权 |

#### 3.X.5 模块交互与时序

```mermaid
sequenceDiagram
    participant U as 用户 / 画布
    participant C as DataSourceController
    participant F as ConnectionFactory
    participant R as DatabaseProfileRegistry
    participant DR as DriverStore
    participant S as DataSourceStore
    participant CI as CredentialCipher
    participant DB as 平台数据库
    participant A as AuditLog
    participant T as 目标数据库
    participant I as DatabaseInspector
    participant E as ExecutionDataSourceProvider

    U->>C: GET /api/data-sources
    C->>S: list()
    S->>DB: SELECT ... FROM data_sources ORDER BY id
    C->>R: resolve(profileId) → displayName
    C-->>U: 数据源列表（不含密码）

    U->>C: POST /api/data-sources（新增）
    C->>C: new DataSourceDefinition(...)
    C->>F: validate(definition)
    F->>R: resolve(profileId)
    F->>DR: resolveForProfile(profile, driverId)
    F-->>C: 校验通过
    C->>S: create(definition, password)
    S->>CI: encrypt(password)
    S->>DB: INSERT INTO data_sources ...
    S-->>C: 返回 id
    C->>A: success("datasource.create", ...)
    C-->>U: 201 {id, name}

    U->>C: POST /api/data-sources/{id}/test
    C->>S: find(id)
    S->>DB: SELECT ... WHERE id=?
    C->>S: passwordForExecution(id)
    S->>DB: SELECT password_cipher ...
    S->>CI: decrypt(cipher)
    C->>I: probe(definition, password)
    I->>T: JDBC connect + isValid(5)
    I-->>C: TestResult(connected, error?)
    C-->>U: {connected, error?}

    U->>C: DELETE /api/data-sources/{id}
    C->>S: deleteUnused(id)
    S->>DB: SELECT ... FOR UPDATE（锁定行）
    S->>DB: SELECT ... FROM processing_task_versions FOR UPDATE
    S->>S: 解析 JSON 检查 sourceId 引用
    S->>DB: DELETE FROM data_sources WHERE id=?
    C->>A: success("datasource.delete", ...)
    C-->>U: 204

    Note over E,T: 任务执行阶段
    E->>S: find(sourceId)
    S->>DB: SELECT definition
    E->>S: passwordForExecution(sourceId)
    S->>CI: decrypt
    E->>F: open(definition, password)
    F->>T: JDBC connect
    F-->>E: Connection
```

说明：
- 控制器层负责权限校验和请求转换；`DataSourceStore` 负责持久化和凭据加解密；`ConnectionFactory` 负责档案解析、驱动校验和连接建立；`DatabaseInspector` 负责元数据发现。
- 新增和修改在 `@Transactional` 内执行，包含配置校验、存储和审计；删除在同一事务内锁定行并扫描引用。
- 连接测试和元数据发现会真实连接目标数据库，不属于平台事务范围。
- `ExecutionDataSourceProvider` 在任务执行阶段使用，不经过控制器鉴权，由上游 `CamelTaskRunner` 保证已授权。

#### 3.X.6 状态及流转

数据源登记本身未定义独立持久化状态机；数据源记录以行存在与否表示状态，无显式状态字段。

| 当前状态 | 触发事件 | 转移条件 | 目标状态 | 副作用 |
|---|---|---|---|---|
| 不存在 | 新增 | 配置校验通过、密码加密成功、事务提交 | 已登记（行存在） | 写入 `data_sources` 行、加密密码、审计记录 |
| 已登记 | 修改 | 配置校验通过、事务提交 | 已登记（字段更新） | 更新配置字段，密码为 null 时保留原密文 |
| 已登记 | 删除 | 无任务版本引用、事务提交 | 不存在（行已删除） | 删除行、审计记录 |
| 已登记 | 删除 | 存在引用或无法安全核验 | 已登记（不变） | 抛出异常，返回 409 |
| 已登记 | 测试连接 | — | 已登记（不变） | 真实连接目标库，返回结果，不修改平台数据 |

```
状态图不适用：数据源记录无独立持久化状态枚举，以行存在性和引用关系管理生命周期。
```

#### 3.X.7 数据访问与一致性

| 设计项 | 实际实现 |
|---|---|
| 读取 / 写入表 | 读写 `data_sources`（含 `password_cipher` 加密列）；删除时读 `processing_task_versions`（FOR UPDATE）扫描 JSON 引用；审计写入 `audit_events`（通过 `AuditLog`）；驱动相关操作涉及 `jdbc_drivers` |
| 事务边界与传播 | 新增、修改、单个删除和批量删除的控制器方法声明 `@Transactional`；配置校验、存储、引用检查和审计在同一事务内；测试和发现不声明事务，独立连接目标库 |
| 并发控制 | 删除使用 `SELECT ... FOR UPDATE` 锁定数据源行和任务版本行；`lockSources` 要求当前有活跃事务；列表和查询无显式锁定，依赖数据库隔离级别 |
| 幂等机制 | 新增无幂等键，重复提交可能创建多条记录（受 `name` 唯一约束限制）；删除已不存在的数据源返回 false/NOT_FOUND；批量删除逐项处理，同一事务内 |
| 数据删除与恢复 | 删除为物理删除（`DELETE FROM data_sources WHERE id=?`）；删除前检查任务版本 JSON 引用，有引用则拒绝；无软删除或回收站机制 |

#### 3.X.8 异常与边界场景

| 异常场景 | 实际触发条件 | 处理逻辑 | 错误码 / 提示 | 数据影响 |
|---|---|---|---|---|
| 配置字段非法 | `DataSourceDefinition` 构造器校验失败（名称超长、profileId 格式不匹配、host 含非法字符、端口越界等） | 捕获 `IllegalArgumentException` / `NullPointerException` | 400 `Invalid data source configuration` | 不写入数据 |
| 档案未知或驱动不匹配 | `ConnectionFactory.validate` 中 `registry.resolve` 或 `drivers.resolveForProfile` 失败 | 同上 | 400 | 不写入数据 |
| 新增密码为空 | `DataSourceStore.create` 检查 password 为 null 或空字符串 | 抛 `IllegalArgumentException` | 400 | 不写入数据 |
| 修改密码为空字符串 | `DataSourceStore.update` 检查 `password != null && password.isEmpty()` | 抛 `IllegalArgumentException` | 400 | 不更新数据 |
| 数据源不存在 | `find(id)` 返回空；`update`/`deleteUnused` 返回 false | 控制器抛 `ResponseStatusException(NOT_FOUND)` | 404 | 无变更 |
| 数据源被任务版本引用 | `deleteUnused` 扫描 JSON 发现 `sourceId` 匹配 | 抛 `IllegalStateException`；单个 → 409；批量 → 标记 REFERENCED | 409（单个）；批量 200 含 failed | 不删除 |
| 任务版本 JSON 解析失败或类型非 ORCH | `deleteUnused` 中 `config` 非对象或 `task_type` 非 ORCH | 抛 `IllegalStateException("Cannot check task references safely")` | 409 | 不删除，需人工核验 |
| 数据库完整性约束冲突 | 删除时外键约束（如 `driver_id` 引用）或其他约束触发 `DataIntegrityViolationException` | 捕获并抛 `ResponseStatusException(CONFLICT)` | 409 | 不删除 |
| 加密/解密失败 | `CredentialCipher` 密钥不可用或密文损坏 | `GeneralSecurityException` 向上传播 | 未在本方法中统一定义 | 需核对密钥配置和日志 |
| 连接测试失败 | 目标库不可达、凭据错误或驱动异常 | `DatabaseInspector.probe` 捕获 `SQLException`，密码脱敏后返回 | 200 `{connected:false, error:"..."}` | 不修改平台数据 |
| 元数据发现越界 | MySQL 请求的 catalog/schema 不在当前连接数据库范围；表身份不一致 | 抛 `SQLException` → `InspectionException` | 500（InspectionException 无专属 HTTP 映射） | 不修改数据 |
| 元数据发现超限 | 表或字段数量达到 1000 上限 | 字段超限时抛 `SQLException("Too many columns")`；表达到上限时截断返回 | 500（字段超限）；200 截断（表） | 不修改数据 |
| 批量删除参数非法 | ids 为 null、空、超过 100 项或含非正整数 | 控制器直接返回 400 | 400 `Invalid data source IDs` | 不进入删除 |
| 连接选项 JSON 序列化失败 | `writeOptions` 中 Jackson 处理异常 | 抛 `IllegalArgumentException("Invalid connection options")` | 400 | 不写入数据 |
| 存储的 options JSON 损坏 | `readOptions` 解析失败 | 抛 `IllegalStateException("Stored connection options are corrupt")` | 500（未专属映射） | 需人工修复数据 |

#### 3.X.9 关联设计与验证

| 关联类型 | 编号 / 名称 | 说明 |
|---|---|---|
| 接口 | API-D290E312（GET `/api/data-sources`）、API-C92BEC2C（POST）、API-ACC1C8C1（PUT）、API-5A197517（DELETE）、API-E1B20777（批量删除）、API-680B8AC3（POST `/{id}/test`）、API-F67F8478（POST `/test-config`）、API-612E1B1C（GET `/profiles`）、API-DE4F2C56（GET `/{id}/tables`）、API-8A19024F（GET `/{id}/columns`） | 覆盖数据源全部 CRUD、测试、档案查询和元数据发现 |
| 数据表 | `data_sources`（主表，含 `password_cipher` 加密列、`version_profile`、`driver_id` 外键、`extra_options` JSON）、`jdbc_drivers`（驱动管理）、`processing_task_versions`（删除引用检查） | 数据源配置持久化和引用完整性 |
| 页面 | PAGE-SOURCE（数据源管理页面） | 列表、新增、修改、删除、连接测试、表和字段浏览 |
| 测试 | `DataSourceApiTest`、`DataSourceStoreTest`、`DataSourceDefinitionTest`、`DataSourceDeletionApiTest`、`DataSourceBatchDeletionApiTest`、`ExecutionDataSourceProviderTest` | H2 自动测试已运行；目标数据库和真实驱动连接待逐项验证 |

关键实现依据：`DataSourceController`（请求转换与事务声明）、`DataSourceDefinition`（字段校验 record）、`DataSourceStore`（持久化、引用检查、凭据加解密）、`ConnectionFactory`（档案解析与连接建立）、`DatabaseProfileRegistry`（档案注册表）、`DatabaseInspector`（JDBC 元数据发现与连接探测）、`CredentialCipher`（AES-256-GCM 加解密）、`ExecutionDataSourceProvider`（运行时连接提供）。以上组件均基于 H2 自动测试验证基本逻辑，目标环境连接、驱动兼容性和分布式场景待现场逐项确认。
