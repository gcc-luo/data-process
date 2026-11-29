# FUNC-SERVICE 与 FUNC-REPORT 详细设计

> 对应模块 MOD-SERVICE（数据应用），覆盖数据服务管理（FUNC-SERVICE）和报表配置管理（FUNC-REPORT）两个功能。FUNC-SERVICE-CALL 和 FUNC-REPORT-RUN 已有独立设计，不在本文展开。

---

## 3.X 数据服务管理（FUNC-SERVICE）

### 3.X.1 功能说明

| 项目 | 内容 |
|---|---|
| 功能描述 | 数据服务的创建、提交审批、审批发布、下线、调用方登记与授权/撤销授权、停用调用方，以及服务列表、调用方列表、授权列表和调用统计的查询。 |
| 触发条件 | 管理员在数据服务管理页面执行创建、发布流程或调用方管理操作。 |
| 前置条件 | 会话有效且具备相应功能权限；创建服务时操作者对目标数据集具有字段级访问权限；创建调用方时关联用户存在且启用。 |
| 执行角色及权限 | 路由级权限：`service.service.read`（列表）、`service.service.create`（创建）、`service.service.submit`（提交/下线）、`service.service.approve`（审批）、`service.caller.read`（调用方/授权/统计列表）、`service.caller.create`（创建调用方）、`service.caller.manage_grant`（授权/撤销）、`service.caller.disable`（停用）。数据级权限：创建服务时校验操作者对目标数据集的字段授权。 |
| 输入 | 创建服务：datasetId、name、fields、limit；创建调用方：name、userId、limitPerMinute；状态变更和授权操作仅需路径参数 id / service / caller。 |
| 输出 | 创建服务返回新服务编号；创建调用方返回编号和一次性令牌（响应头 `Cache-Control: no-store`）；列表查询返回服务、调用方、授权或统计数组；状态变更返回 204。 |
| 后置条件 | 创建服务写入 `data_services`（DRAFT）并记录审计；状态变更修改 `data_services.state` 并记录审计；调用方创建写入 `service_callers`（含令牌 SHA-256 摘要）并记录审计；授权/撤销修改 `service_grants` 并记录审计；停用调用方修改 `service_callers.enabled` 并记录审计。 |

### 3.X.2 输入与输出规则

| 参数 / 数据项 | 类型 | 必填 | 校验 / 默认值 | 含义 |
|---|---|---|---|---|
| `datasetId` | long | 创建服务时必填 | 操作者数据策略可访问的数据集 | 目标数据集编号 |
| `name` | string | 创建服务/调用方时必填 | 非空、最多 160 字符 | 服务或调用方名称 |
| `fields` | array\<string\> | 创建服务时必填 | 1–100 个不重复非空字段；须为数据集 `dataset_fields` 中已存在的字段 | 服务授权输出的字段列表 |
| `limit` | integer | 创建服务时必填 | 1–1000 | 单次查询最大行数 |
| `userId` | long | 创建调用方时必填 | 关联用户须存在且 `enabled=TRUE` | 调用方绑定的平台用户 |
| `limitPerMinute` | integer | 创建调用方时必填 | 1–10000 | 每分钟调用上限 |
| `id`（路径） | long | 状态变更时必填 | 服务或调用方编号 | 操作目标 |
| `service` / `caller`（路径） | long | 授权/撤销时必填 | 服务和调用方编号 | 授权关系两端 |
| 服务列表 | ServiceView[] | 查询成功 | `[{id, datasetId, name, fields, limit, state}]` | 全部已登记服务 |
| 调用方列表 | CallerView[] | 查询成功 | `[{id, name, userId, enabled, limitPerMinute}]` | 全部调用方（不含令牌） |
| 授权列表 | Grant[] | 查询成功 | `[{serviceId, callerId}]` | 服务与调用方授权关系 |
| 调用统计 | Usage[] | 查询成功 | `[{serviceId, callerId, total, successful, failed}]` | 按服务和调用方汇总 |
| 创建调用方响应 | CallerSecret | 创建成功 | `{id, token}`，响应头 `Cache-Control: no-store` | 令牌仅在此处返回一次 |

### 3.X.3 业务处理流程

```mermaid
flowchart TD
    A[管理员发起操作] --> B{操作类型}
    B -->|创建服务| C[校验数据集字段权限及参数]
    C --> D[写入 DRAFT 服务并记录审计]
    B -->|提交| E[DRAFT/OFFLINE → PENDING]
    B -->|审批| F[PENDING → PUBLISHED]
    B -->|下线| G[PUBLISHED → OFFLINE]
    B -->|创建调用方| H[生成随机令牌并保存摘要]
    H --> I[返回令牌并设置 no-store]
    B -->|授权| J[检查服务 PUBLISHED 且调用方启用后写入授权]
    B -->|撤销| K[删除授权关系]
    B -->|停用调用方| L[设置 enabled=FALSE]
    B -->|查询| M[读取列表并返回]
```

| 步骤 | 执行主体 | 处理动作 | 条件 / 分支 | 输出或副作用 |
|---|---|---|---|---|
| 1 | 控制器 | 从会话提取用户身份，路由到对应操作 | 身份无效 | 返回 403 |
| 2 | 控制器 / 策略存储 | 创建服务时解析操作者数据策略，校验字段是否在策略允许范围内 | 字段不在策略中或数据集无权 | 返回 403 |
| 3 | 服务目录存储 | 校验参数（名称、字段数量及唯一性、行数范围），写入 `data_services` | 参数无效 | 抛出 `IllegalArgumentException` → 400 |
| 4 | 服务目录存储 | 状态变更使用条件 UPDATE，仅匹配合法源状态时成功 | 状态不匹配 | 抛出 `IllegalStateException` → 409 |
| 5 | 服务目录存储 | 创建调用方：生成 32 字节随机令牌、计算 SHA-256 摘要、保存调用方记录 | 用户不存在或停用、参数无效 | 抛出 `IllegalArgumentException` → 400 |
| 6 | 服务目录存储 | 授权：在事务中锁定服务行（`FOR UPDATE`），检查服务为 PUBLISHED 且调用方启用，写入 `service_grants` | 服务未发布或调用方停用 | 抛出 `IllegalArgumentException` → 400 |
| 7 | 控制器 / 审计 | 操作成功后记录审计日志 | — | 审计写入 |

### 3.X.4 业务规则

| 规则编号 | 触发条件 | 判断逻辑 | 处理结果 |
|---|---|---|---|
| SVC-01 | 创建服务 | 字段列表非空、不超过 100 个、无重复、无空值；行数限制 1–1000；名称非空且 ≤160 字符 | 不满足抛出 `IllegalArgumentException`。 |
| SVC-02 | 创建服务 | 字段须存在于 `dataset_fields` 表中该数据集下 | 不满足抛出 `IllegalArgumentException`（"Unknown dataset field"）。 |
| SVC-03 | 创建服务 | 操作者数据策略的字段集合须包含所有请求字段 | 不满足抛出 `SecurityException` → 403。 |
| SVC-04 | 提交服务 | 当前状态为 DRAFT 或 OFFLINE | 条件 UPDATE 影响行数 ≠ 1 时抛出 `IllegalStateException` → 409。 |
| SVC-05 | 审批服务 | 当前状态为 PENDING | 条件 UPDATE 影响行数 ≠ 1 时 → 409。 |
| SVC-06 | 下线服务 | 当前状态为 PUBLISHED | 条件 UPDATE 影响行数 ≠ 1 时 → 409。 |
| SVC-07 | 创建调用方 | 名称非空 ≤160 字符；关联用户存在且启用；限流 1–10000 | 不满足抛出 `IllegalArgumentException` → 400。 |
| SVC-08 | 授权 | 服务为 PUBLISHED（`FOR UPDATE` 锁定）且调用方 `enabled=TRUE` | 不满足抛出 `IllegalArgumentException` → 400；唯一约束冲突抛出 `DataIntegrityViolationException` → 409。 |
| SVC-09 | 撤销授权 | 授权关系存在 | 删除影响行数 ≠ 1 时抛出 `IllegalArgumentException` → 400。 |
| SVC-10 | 停用调用方 | 调用方存在 | 更新影响行数 ≠ 1 时抛出 `IllegalArgumentException` → 400。 |
| SVC-11 | 令牌生成 | 使用 `SecureRandom` 生成 32 字节，Base64 URL-safe 无填充编码 | 令牌仅在创建响应中返回一次，数据库仅保存 SHA-256 摘要。 |

### 3.X.5 模块交互与时序

```mermaid
sequenceDiagram
    participant U as 管理页面
    participant C as ServiceManagementController
    participant P as DatasetPolicyStore
    participant S as ServiceCatalogStore
    participant DB as 平台数据库
    participant A as AuditLog
    U->>C: 创建服务 / 提交 / 审批 / 下线 / 调用方操作
    alt 创建服务
        C->>P: 解析操作者数据集策略
        P-->>C: 策略（字段集合）
        C->>S: 校验参数并创建 DRAFT 服务
        S->>DB: INSERT data_services
    end
    alt 状态变更
        C->>S: submit / publish / withdraw
        S->>DB: UPDATE data_services SET state（条件匹配）
    end
    alt 创建调用方
        C->>S: createCaller
        S->>DB: INSERT service_callers（含令牌摘要）
        S-->>C: CallerSecret（id, token）
    end
    alt 授权
        C->>S: grant
        S->>DB: SELECT FOR UPDATE + INSERT service_grants
    end
    C->>A: 记录审计
    C-->>U: 响应
```

创建服务使用 `REPEATABLE_READ` 隔离级别；授权操作在 `TransactionTemplate` 中使用 `FOR UPDATE` 锁定服务行。状态变更为独立 `@Transactional`，审计写入与业务操作在同一事务中（审计失败可能影响业务事务）。

### 3.X.6 状态及流转

| 当前状态 | 触发事件 | 转移条件 | 目标状态 | 副作用 |
|---|---|---|---|---|
| —（不存在） | 创建服务 | 参数及权限校验通过 | DRAFT | 插入 `data_services` 记录。 |
| DRAFT | 提交 | 条件 UPDATE 匹配 | PENDING | 状态更新，记录审计。 |
| OFFLINE | 提交 | 条件 UPDATE 匹配 | PENDING | 状态更新，记录审计。 |
| PENDING | 审批 | 条件 UPDATE 匹配 | PUBLISHED | 状态更新，记录审计。 |
| PUBLISHED | 下线 | 条件 UPDATE 匹配 | OFFLINE | 状态更新，记录审计。 |
| PUBLISHED | 提交（非法） | 条件不匹配 | 不变 | 抛出 `IllegalStateException` → 409。 |
| DRAFT | 审批（非法） | 条件不匹配 | 不变 | 抛出 `IllegalStateException` → 409。 |
| DRAFT | 下线（非法） | 条件不匹配 | 不变 | 抛出 `IllegalStateException` → 409。 |

调用方状态：

| 当前状态 | 触发事件 | 转移条件 | 目标状态 | 副作用 |
|---|---|---|---|---|
| —（不存在） | 创建调用方 | 参数有效、用户存在且启用 | enabled=TRUE | 插入 `service_callers`，返回一次性令牌。 |
| enabled=TRUE | 停用 | 调用方存在 | enabled=FALSE | 更新 `service_callers.enabled`。 |

```mermaid
stateDiagram-v2
    [*] --> DRAFT: 创建服务
    DRAFT --> PENDING: 提交
    OFFLINE --> PENDING: 提交
    PENDING --> PUBLISHED: 审批
    PUBLISHED --> OFFLINE: 下线
```

### 3.X.7 数据访问与一致性

| 设计项 | 实际实现 |
|---|---|
| 读取 / 写入表 | 读取 `dataset_fields`、`data_services`、`service_callers`、`service_grants`、`service_invocations`、`users`；写入 `data_services`、`service_callers`、`service_grants`；审计通过 `AuditLog` 写入。 |
| 事务边界与传播 | 创建服务使用 `@Transactional(isolation = REPEATABLE_READ)`；状态变更、调用方创建、授权、撤销、停用均使用 `@Transactional`；授权内部使用 `TransactionTemplate` + `FOR UPDATE`。审计与业务操作在同一事务中。 |
| 并发控制 | 授权时 `SELECT ... FOR UPDATE` 锁定服务行；调用方限流在 `begin` 中锁定调用方行（属于 FUNC-SERVICE-CALL 范围）；状态变更通过条件 UPDATE 防止非法转移。 |
| 幂等机制 | 列表查询为只读幂等；创建服务无幂等键，重复创建产生新记录；状态变更为条件 UPDATE，重复提交在状态已变更时返回 409。 |
| 数据删除与恢复 | 本功能不删除服务记录；撤销授权删除 `service_grants` 行；停用调用方为逻辑停用（`enabled=FALSE`），不做物理删除。 |

### 3.X.8 异常与边界场景

| 异常场景 | 实际触发条件 | 处理逻辑 | 错误码 / 提示 | 数据影响 |
|---|---|---|---|---|
| 服务名称或字段无效 | 名称为空/超长、字段为空/重复/超 100、行数超范围 | `IllegalArgumentException` 由异常处理器捕获 | 400 `"Invalid service configuration"` | 不写入数据库。 |
| 字段不在数据集中 | 请求字段不在 `dataset_fields` 表对应数据集下 | `IllegalArgumentException`（"Unknown dataset field"） | 400 | 不写入数据库。 |
| 操作者无数据权限 | 字段不在操作者数据策略允许范围内 | `SecurityException` | 403 | 不写入数据库。 |
| 非法状态转移 | 服务不处于操作要求的源状态 | `IllegalStateException` 由异常处理器捕获 | 409 `"Service state or configuration conflicts"` | 状态不变。 |
| 授权冲突 | 服务与调用方授权关系已存在（唯一约束） | `DataIntegrityViolationException` 由异常处理器捕获 | 409 `"Service state or configuration conflicts"` | 不创建重复授权。 |
| 调用方名称重复 | `service_callers.name` 唯一约束冲突 | `DataIntegrityViolationException` | 409 | 不创建重复调用方。 |
| 关联用户不存在或停用 | 创建调用方时用户查询为空 | `IllegalArgumentException` | 400 | 不写入数据库。 |
| 撤销不存在的授权 | `service_grants` 中无匹配行 | `IllegalArgumentException` | 400 | 无数据变化。 |
| 停用不存在的调用方 | `service_callers` 中无匹配 id | `IllegalArgumentException` | 400 | 无数据变化。 |

### 3.X.9 关联设计与验证

| 关联类型 | 编号 / 名称 | 说明 |
|---|---|---|
| 接口 | API-3490FC84 `GET /api/services` | 服务列表查询 |
| 接口 | API-D6222F50 `POST /api/services` | 创建数据服务 |
| 接口 | API-1ED92D05 `POST /api/services/{id}/submit` | 提交数据服务 |
| 接口 | API-A2D1EA2F `POST /api/services/{id}/approve` | 审批发布数据服务 |
| 接口 | API-F0E2B8CA `POST /api/services/{id}/withdraw` | 下线数据服务 |
| 接口 | API-AE9639DB `GET /api/service-callers` | 调用方列表查询 |
| 接口 | API-7E38B7FF `POST /api/service-callers` | 创建调用方（待确认接口编号） |
| 接口 | API-650C515F `POST /api/service-callers/{id}/disable` | 停用调用方（待确认接口编号） |
| 接口 | API-8DC80669 `POST /api/services/{service}/callers/{caller}` | 授权调用方 |
| 接口 | API-E2C79E37 `POST /api/services/{service}/callers/{caller}/revoke` | 撤销调用方授权 |
| 接口 | API-14B95AD1 `GET /api/service-grants` | 授权列表查询 |
| 接口 | API-75BECCF0 `GET /api/service-usage` | 调用统计查询 |
| 数据表 | `data_services` | 服务定义（id, creator_id, dataset_id, name, fields_json, row_limit, state, created_at） |
| 数据表 | `service_callers` | 调用方（id, name, user_id, token_hash, enabled, limit_per_minute, window_epoch, window_count, user_security_version） |
| 数据表 | `service_grants` | 授权关系（service_id, caller_id） |
| 数据表 | `service_invocations` | 调用记录（FUNC-SERVICE-CALL 写入，FUNC-SERVICE 的 usage 查询读取） |
| 页面 | PAGE-SERVICE | 数据服务管理页面（待确认页面编号） |
| 测试 | H2 自动测试已运行 | `ServiceManagementController` 相关测试通过；外部调用方和目标环境待验。 |

关键实现依据：`ServiceManagementController`（全部端点）、`ServiceCatalogStore.createService/submit/publish/withdraw/createCaller/grant/revoke/disableCaller/services/callers/grants/usage`、`DatasetPolicyStore.resolve`、`PermissionCatalog`（路由及权限注册）。

---

## 3.Y 报表配置管理（FUNC-REPORT）

### 3.Y.1 功能说明

| 项目 | 内容 |
|---|---|
| 功能描述 | 个人报表的创建、修改、删除和列表查询；个人看板的创建、修改、删除和列表查询。报表保存查询配置（PREVIEW 明细或 ANALYSIS 聚合），运行时重新解析数据集策略（运行逻辑见 FUNC-REPORT-RUN）。 |
| 触发条件 | 用户在报表管理页面创建、编辑、删除报表或看板。 |
| 前置条件 | 会话有效且具备相应功能权限；创建/修改报表时操作者对目标数据集具有访问权限；看板引用的报表须属于当前用户。 |
| 执行角色及权限 | 路由级权限：`report.report.read`（报表列表）、`report.report.create`（创建报表）、`report.report.update`（修改报表）、`report.report.delete`（删除报表）、`report.dashboard.read`（看板列表）、`report.dashboard.create`（创建看板）、`report.dashboard.update`（修改看板）、`report.dashboard.delete`（删除看板）。数据级权限：创建/修改报表时校验操作者对目标数据集的访问权限（`DatasetPolicyStore.resolve`）。 |
| 输入 | 创建/修改报表：datasetId、name、chartType（TABLE/BAR/LINE）、kind（PREVIEW/ANALYSIS）、configuration（JSON 对象）；创建/修改看板：name、reports（报表编号列表）。 |
| 输出 | 创建报表/看板返回新编号；修改/删除返回 204；列表查询返回报表或看板数组。 |
| 后置条件 | 创建/修改/删除报表写入 `reports` 表并记录审计；创建/修改看板写入 `dashboards` 和 `dashboard_reports` 并记录审计；删除看板级联删除 `dashboard_reports` 关联行。 |

### 3.Y.2 输入与输出规则

| 参数 / 数据项 | 类型 | 必填 | 校验 / 默认值 | 含义 |
|---|---|---|---|---|
| `datasetId` | long | 创建/修改报表时必填 | 操作者可访问的数据集 | 目标数据集编号 |
| `name` | string | 创建/修改报表或看板时必填 | 非空、最多 160 字符 | 报表或看板名称 |
| `chartType` | string | 创建/修改报表时必填 | TABLE、BAR 或 LINE | 图表展示类型 |
| `kind` | string | 创建/修改报表时必填 | PREVIEW 或 ANALYSIS | 查询类型 |
| `configuration` | JSON object | 创建/修改报表时必填 | 非空 JSON 对象；序列化后 ≤ 100000 字符；PREVIEW 时反序列化为 `{fields, limit}`；ANALYSIS 时反序列化为 `AnalysisQueryEngine.Query` | 查询配置 |
| `configuration.fields` | array\<string\> | PREVIEW 时必填 | 预览字段列表 | 明细查询字段 |
| `configuration.limit` | integer | PREVIEW 时必填 | 查询行数上限 | 明细查询限制 |
| `configuration.groups` | array\<string\> | ANALYSIS 时 | 最多 20 个分组字段 | 聚合分组 |
| `configuration.metrics` | array\<object\> | ANALYSIS 时 | 1–20 项；操作 COUNT/SUM/AVG/MIN/MAX | 聚合指标 |
| `configuration.filters` | array\<object\> | ANALYSIS 时 | 最多 20 项 | 过滤条件 |
| `configuration.sort` | array\<object\> | 否 | 最多 20 项；字段不重复 | 排序 |
| `reports`（看板） | array\<long\> | 创建/修改看板时必填 | 1–50 个不重复编号；每个报表须属于当前用户 | 看板包含的报表 |
| 报表列表 | Report[] | 查询成功 | `[{id, datasetId, name, chartType, kind, configuration}]` | 当前用户的报表 |
| 看板列表 | Dashboard[] | 查询成功 | `[{id, name, reports}]` | 当前用户的看板 |

### 3.Y.3 业务处理流程

```mermaid
flowchart TD
    A[用户发起报表或看板操作] --> B{操作类型}
    B -->|创建报表| C[校验数据集权限及配置格式]
    C --> D[保存报表到 reports 表并记录审计]
    B -->|修改报表| E[查找当前用户报表]
    E --> F[重新校验数据集权限及配置]
    F --> G[更新 reports 表并记录审计]
    B -->|删除报表| H[删除当前用户报表]
    H --> I{看板引用冲突?}
    I -->|是| J[返回 409]
    I -->|否| K[记录审计并返回 204]
    B -->|创建看板| L[校验报表归属及参数]
    L --> M[在事务中写入 dashboards 和 dashboard_reports]
    B -->|修改看板| N[在事务中更新看板名称并重建报表关联]
    B -->|删除看板| O[在事务中级联删除关联和看板]
    B -->|查询| P[按当前用户读取列表]
```

| 步骤 | 执行主体 | 处理动作 | 条件 / 分支 | 输出或副作用 |
|---|---|---|---|---|
| 1 | 控制器 | 从会话提取用户身份 | 身份无效 | 返回 403 |
| 2 | 控制器 / 策略存储 | 创建/修改报表时解析操作者数据集权限 | 权限不足 | 返回 403 |
| 3 | 控制器 | 校验 configuration 为 JSON 对象，按 kind 反序列化为 PreviewConfig 或 AnalysisQueryEngine.Query | 格式或类型无效 | 返回 400 |
| 4 | 报表存储 | 校验名称、chartType、kind、配置长度；写入/更新/删除 `reports` | 参数无效 | 抛出 `IllegalArgumentException` → 400 |
| 5 | 报表存储 | 看板操作在事务中校验每个引用报表属于当前用户，写入/更新 `dashboards` 和 `dashboard_reports` | 引用报表不属于用户 | 抛出 `IllegalArgumentException` → 400 |
| 6 | 控制器 | 删除报表时捕获 `DataIntegrityViolationException` | 看板引用冲突 | 返回 409 |
| 7 | 控制器 / 审计 | 操作成功后记录审计日志 | — | 审计写入 |

### 3.Y.4 业务规则

| 规则编号 | 触发条件 | 判断逻辑 | 处理结果 |
|---|---|---|---|
| RPT-01 | 创建/修改报表 | 名称非空 ≤160 字符；chartType ∈ {TABLE, BAR, LINE}；kind ∈ {PREVIEW, ANALYSIS}；配置 JSON 非空且序列化 ≤ 100000 字符 | 不满足抛出 `IllegalArgumentException`。 |
| RPT-02 | 创建/修改报表 | 配置为 JSON 对象；PREVIEW 时可反序列化为 `{fields, limit}`；ANALYSIS 时可反序列化为 `AnalysisQueryEngine.Query` | 不满足抛出 `IllegalArgumentException` 或 `JsonProcessingException` → 400。 |
| RPT-03 | 创建/修改报表 | 操作者对目标数据集具有访问权限（`policies.resolve`） | 权限不足抛出 `SecurityException` → 403。 |
| RPT-04 | 修改/删除报表 | 以 `owner_id` 和 `id` 查找 | 不存在返回 404。 |
| RPT-05 | 删除报表 | 报表仍被看板引用（外键约束） | `DataIntegrityViolationException` → 409。 |
| RPT-06 | 创建/修改看板 | 名称非空 ≤160 字符；报表列表 1–50 个不重复非空编号 | 不满足抛出 `IllegalArgumentException` → 400。 |
| RPT-07 | 创建/修改看板 | 每个引用报表须属于当前用户（`report(owner, id)` 非空） | 不满足抛出 `IllegalArgumentException` → 400。 |
| RPT-08 | 修改看板 | 在事务中 `SELECT ... FOR UPDATE` 锁定看板行 | 看板不存在返回 404。 |
| RPT-09 | 删除看板 | 在事务中级联删除 `dashboard_reports` 后删除 `dashboards` | 看板不存在返回 false → 404。 |
| RPT-10 | 报表与看板隔离 | 报表和看板均为 `owner_id` 隔离，查询和修改只操作当前用户的记录 | 不能查看或修改他人报表/看板。 |

### 3.Y.5 模块交互与时序

```mermaid
sequenceDiagram
    participant U as 报表页面
    participant C as ReportController
    participant P as DatasetPolicyStore
    participant R as ReportStore
    participant DB as 平台数据库
    participant A as AuditLog
    U->>C: 创建/修改/删除报表或看板
    alt 创建报表
        C->>P: 解析操作者数据集权限
        P-->>C: 策略
        C->>C: 校验 configuration 反序列化
        C->>R: validateReport + createReport
        R->>DB: INSERT reports
    end
    alt 修改报表
        C->>R: report(owner, id)
        R->>DB: SELECT reports WHERE owner_id AND id
        C->>P: 重新解析数据集权限
        C->>R: updateReport
        R->>DB: UPDATE reports WHERE owner_id
    end
    alt 删除报表
        C->>R: deleteReport(owner, id)
        R->>DB: DELETE reports WHERE owner_id
    end
    alt 创建看板
        C->>R: createDashboard
        R->>DB: SELECT 校验引用报表归属
        R->>DB: INSERT dashboards + INSERT dashboard_reports
    end
    C->>A: 记录审计
    C-->>U: 响应
```

创建/修改报表使用 `REPEATABLE_READ` 隔离级别；看板创建/修改/删除使用 `TransactionTemplate` 保证 `dashboards` 和 `dashboard_reports` 的原子性；看板修改和删除使用 `SELECT ... FOR UPDATE` 锁定看板行。

### 3.Y.6 状态及流转

报表和看板没有独立的状态机。报表为创建后可修改、删除（无引用时）的持久化配置；看板为创建后可修改、删除的持久化配置。

| 当前状态 | 触发事件 | 转移条件 | 目标状态 | 副作用 |
|---|---|---|---|---|
| 不存在 | 创建报表 | 参数及权限校验通过 | 已保存 | 插入 `reports` 记录。 |
| 已保存 | 修改报表 | 报表属于当前用户 | 已更新 | 更新 `reports` 记录。 |
| 已保存 | 删除报表 | 报表属于当前用户且无看板引用 | 已删除 | 删除 `reports` 记录。 |
| 已保存 | 删除报表 | 报表被看板引用 | 不变 | 返回 409。 |
| 不存在 | 创建看板 | 参数有效且引用报表属于当前用户 | 已保存 | 插入 `dashboards` 和 `dashboard_reports`。 |
| 已保存 | 修改看板 | 看板属于当前用户 | 已更新 | 更新 `dashboards` 名称，重建 `dashboard_reports`。 |
| 已保存 | 删除看板 | 看板属于当前用户 | 已删除 | 级联删除 `dashboard_reports` 和 `dashboards`。 |

状态机图不适用于无显式状态实体的配置管理。

### 3.Y.7 数据访问与一致性

| 设计项 | 实际实现 |
|---|---|
| 读取 / 写入表 | 读取 `reports`、`dashboards`、`dashboard_reports`；写入 `reports`、`dashboards`、`dashboard_reports`；通过 `DatasetPolicyStore` 读取数据集策略。 |
| 事务边界与传播 | 创建/修改报表使用 `@Transactional(isolation = REPEATABLE_READ)`；删除报表使用 `@Transactional`；看板创建/修改/删除使用 `TransactionTemplate`，修改和删除中 `SELECT ... FOR UPDATE` 锁定看板行。 |
| 并发控制 | 看板修改和删除使用 `FOR UPDATE` 锁定看板行；报表修改通过 `owner_id` 条件 UPDATE 隔离；`dashboard_reports` 使用 `(dashboard_id, report_id)` 主键和 `(dashboard_id, ordinal_no)` 唯一约束。 |
| 幂等机制 | 列表查询为只读幂等；创建报表/看板无幂等键，重复创建产生新记录；修改和删除通过 `owner_id` 条件确保只能操作自己的记录。 |
| 数据删除与恢复 | 删除报表为物理删除（`DELETE FROM reports WHERE id=? AND owner_id=?`）；删除看板级联删除关联行（先删 `dashboard_reports` 再删 `dashboards`）；被看板引用的报表不能删除（外键约束 → 409）。 |

### 3.Y.8 异常与边界场景

| 异常场景 | 实际触发条件 | 处理逻辑 | 错误码 / 提示 | 数据影响 |
|---|---|---|---|---|
| 报表名称或类型无效 | 名称为空/超长、chartType 不在枚举中、kind 不在枚举中 | `IllegalArgumentException` 由 `validateReport` 抛出 | 400 `"Invalid report configuration"` | 不写入数据库。 |
| 配置 JSON 无效 | 配置为空、非对象或不可反序列化 | `IllegalArgumentException` 或 `JsonProcessingException` | 400 `"Invalid report configuration"` | 不写入数据库。 |
| 配置超长 | JSON 序列化超过 100000 字符 | `IllegalArgumentException` 由 `validateReport` 抛出 | 400 | 不写入数据库。 |
| 数据集权限不足 | `policies.resolve` 抛出 `SecurityException` | 控制器捕获 | 403 | 不写入数据库。 |
| 报表不存在或不属于用户 | `report(owner, id)` 返回空 | 控制器检查后抛出 `ResponseStatusException` | 404 | 无数据变化。 |
| 报表被看板引用 | 删除报表时外键约束冲突 | `DataIntegrityViolationException` 由控制器捕获 | 409 `"Report is used by a dashboard"` | 报表保持不变。 |
| 看板引用无效报表 | 创建/修改看板时引用报表不属于当前用户 | `IllegalArgumentException` | 400 `"Invalid dashboard"` | 事务回滚，不写入。 |
| 看板参数无效 | 报表列表为空、超 50、含重复或 null | `IllegalArgumentException` 由 `validateDashboard` 抛出 | 400 `"Invalid dashboard"` | 不写入数据库。 |
| 看板不存在 | 修改/删除时 `FOR UPDATE` 查询为空 | 返回 false | 404 | 无数据变化。 |

### 3.Y.9 关联设计与验证

| 关联类型 | 编号 / 名称 | 说明 |
|---|---|---|
| 接口 | API-119DBA83 `GET /api/reports` | 报表列表查询 |
| 接口 | API-01BB8733 `POST /api/reports` | 创建报表 |
| 接口 | API-1372487F `PUT /api/reports/{id}` | 修改报表 |
| 接口 | API-EEAC5EF4 `DELETE /api/reports/{id}` | 删除报表 |
| 接口 | API-20EDC0FE `GET /api/dashboards` | 看板列表查询（待确认接口编号） |
| 接口 | `POST /api/dashboards` | 创建看板（待确认接口编号） |
| 接口 | `PUT /api/dashboards/{id}` | 修改看板（待确认接口编号） |
| 接口 | `DELETE /api/dashboards/{id}` | 删除看板（待确认接口编号） |
| 数据表 | `reports` | 报表配置（id, owner_id, dataset_id, name, chart_type, query_kind, query_config, created_at） |
| 数据表 | `dashboards` | 看板（id, owner_id, name, created_at） |
| 数据表 | `dashboard_reports` | 看板-报表关联（dashboard_id, report_id, ordinal_no） |
| 页面 | PAGE-REPORT | 报表与看板管理页面（待确认页面编号） |
| 关联功能 | FUNC-REPORT-RUN | 报表运行时查询（独立设计） |
| 关联功能 | FUNC-QUERY | 数据集策略查询（报表创建时校验权限、运行时执行查询） |
| 测试 | H2 自动测试已运行 | `ReportController` 相关测试通过；目标环境待验。 |

关键实现依据：`ReportController`（全部端点）、`ReportStore.createReport/updateReport/deleteReport/report/reports/createDashboard/updateDashboard/deleteDashboard/dashboards`、`DatasetPolicyStore.resolve`、`AnalysisQueryEngine.Query`、`ReportController.PreviewConfig`、`PermissionCatalog`（路由及权限注册）。
