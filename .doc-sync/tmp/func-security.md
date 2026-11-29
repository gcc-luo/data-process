### 3.X 用户、角色与审计管理（FUNC-SECURITY）

> 本节覆盖系统管理模块中用户管理、角色管理、部门管理、菜单管理、权限分配、在线会话、审计日志查看和用户导入导出等管理功能。FUNC-SECURITY-SESSION（会话登录与权限刷新）已有独立设计，不在本节展开。

#### 3.X.1 功能说明

| 项目 | 内容 |
|---|---|
| 功能描述 | 组织机构（部门、用户、角色、菜单）的增删改查，角色权限配置，在线会话管理，审计日志查询与导出，以及用户批量导入导出。 |
| 触发条件 | 具有对应系统管理权限的用户从系统管理页面或 API 发起操作。 |
| 前置条件 | 用户会话有效并持有相应操作权限（如 `system.user.create`、`system.role.assign_permissions`、`system.audit.read` 等）；目标资源存在。 |
| 执行角色及权限 | 按操作类型分别需要 `system.department.*`、`system.role.*`、`system.user.*`、`system.menu.*`、`system.audit.read`、`system.permission.read` 等权限；部分操作受细粒度权限二次约束（如无 `system.user.assign_roles` 权限时不能分配角色）。 |
| 输入 | 部门：名称、上级、排序、负责人、联系方式、启停；角色：名称、标识、描述、排序、启停；用户：账号、姓名、密码、部门、手机、邮箱、角色、启停；菜单：名称、上级、类型、路由、组件、图标、排序、可见、启停；审计：操作、操作者、结果、时间范围、分页。 |
| 输出 | 组织快照（部门、角色、用户、菜单、权限目录）；各操作的资源编号或空响应；审计分页列表或 CSV 导出；在线会话列表。 |
| 后置条件 | 变更操作写入审计事件；用户删除或停用同步禁用关联的服务调用方；密码重置刷新安全版本并标记强制修改；所有变更在平台库事务内完成。 |

#### 3.X.2 输入与输出规则

| 参数 / 数据项 | 类型 | 必填 | 校验 / 默认值 | 含义 |
|---|---|---|---|---|
| 部门 `name` | string | 是 | 去空格后 1–160 字符，不得含前后空格 | 部门名称 |
| 部门 `parentId` | long | 否 | 父部门须存在；不得形成环 | 上级部门 |
| 部门 `sortOrder` | integer | 否 | 默认 0，范围 0–100000 | 排序权重 |
| 部门 `leader` / `phone` / `email` | string | 否 | 各不超过 160/48/160 字符；空串规范化为 null | 联系信息 |
| 部门 `enabled` | boolean | 否 | 默认 true | 启停状态 |
| 角色 `name` | string | 是 | 去空格后 1–160 字符 | 角色名称 |
| 角色 `roleKey` | string | 是 | 字母开头，后续仅字母、数字、下划线、点、横线，2–160 字符；全局唯一 | 角色标识 |
| 角色 `description` | string | 否 | 去空格后最多 500 字符 | 角色描述 |
| 用户 `username` | string | 是 | 去空格后 2–160 字符，不含空格；全局唯一 | 登录账号 |
| 用户 `nickname` | string | 否 | 去空格后最多 160 字符；缺省取 username | 显示名称 |
| 用户 `password` | string | 新增必填 | 遵循密码策略：至少 8 位，至少三类字符（大写、小写、数字、特殊），不含空白和账号名，UTF-8 不超过 72 字节 | 登录密码 |
| 用户 `departmentId` | long | 是 | 部门须存在且启用 | 所属部门 |
| 用户 `roles` | set\<long\> | 否 | 无 `system.user.assign_roles` 权限时忽略；角色须存在 | 关联角色 |
| 用户 `enabled` | boolean | 否 | 无 `system.user.set_status` 权限时默认 true | 启停状态 |
| 菜单 `name` / `menuType` | string | 是 | 名称 1–160 字符；类型仅 D（目录）或 M（菜单） | 菜单名称和类型 |
| 菜单 `routePath` | string | M 必填 | 去空格后以 `/` 开头；全局唯一（M 类型） | 前端路由 |
| 菜单 `component` | string | M 必填 | 去空格后最多 160 字符 | 前端组件标识 |
| 权限 `permissions` | set\<string\> | 是 | 每项必须在 `PermissionCatalog` 登记；不能授予操作者未持有的权限 | 角色权限集合 |
| 审计 `action` / `actor` / `result` | string | 否 | action 最多 160 字符；result 限 SUCCESS / FAILURE | 筛选条件 |
| 审计 `from` / `to` | string | 否 | 格式 `yyyy-MM-ddTHH:mm`；from 不晚于 to | 时间范围 |
| 审计 `offset` / `limit` | integer | 否 | offset 默认 0，范围 0–100000；limit 默认 50，范围 1–100 | 分页参数 |
| 导入文件 | CSV 文本 | 是 | UTF-8 编码，最多 500 行；列：账号、姓名、密码、部门ID、手机、邮箱 | 用户批量导入 |

#### 3.X.3 业务处理流程

组织管理操作通过 `OrganizationController` 接收请求，委托 `OrganizationService` 执行。所有变更操作在事务内先获取全局组织锁（`platform_settings` 行级锁 FOR UPDATE），然后执行校验和写入，成功后由控制器记录审计事件。快照查询按当前用户权限过滤返回内容。

```mermaid
flowchart TD
    A[用户发起管理操作] --> B[安全链校验会话和路由权限]
    B --> C{操作类型}
    C -->|快照查询| D[按权限过滤读取部门/角色/用户/菜单]
    C -->|变更操作| E[事务内获取组织锁]
    E --> F[校验输入及业务约束]
    F --> G[写入平台库]
    G --> H[记录审计事件]
    D --> I[返回组织快照或列表]
    H --> I
```

| 步骤 | 执行主体 | 处理动作 | 条件 / 分支 | 输出或副作用 |
|---|---|---|---|---|
| 1 | 安全链与控制器 | 校验会话、匹配路由权限码 | 未认证或权限不足 | 返回 401/403 |
| 2 | OrganizationService | 变更操作获取组织锁（`SELECT ... FOR UPDATE`） | 锁获取失败 | 事务异常 |
| 3 | OrganizationService | 校验输入（名称、层级环检测、角色标识格式、密码策略、权限范围等） | 校验失败 | 抛出 `IllegalArgumentException` 或 `IllegalStateException` |
| 4 | OrganizationService | 执行写入（INSERT/UPDATE/DELETE） | 唯一约束冲突 | 抛出 `DataIntegrityViolationException` |
| 5 | 控制器 | 调用 `AuditLog.success` 记录审计 | 审计写入异常 | 异常传播至事务 |
| 6 | 控制器 | 返回 201（新增）或 204（修改/删除） | 成功 | 资源编号或空响应 |

#### 3.X.4 业务规则

| 规则编号 | 触发条件 | 判断逻辑 | 处理结果 |
|---|---|---|---|
| SEC-01 | 部门停用 | 停用部门时检查该部门及子树中是否仍有启用子部门或在职用户 | 存在则拒绝停用。 |
| SEC-02 | 部门删除 | 检查无子部门且无关联用户 | 有子部门或用户则拒绝。 |
| SEC-03 | 部门层级 | 校验父部门存在且移动后不形成环 | 检测到环则拒绝。 |
| SEC-04 | 默认管理员角色 | 角色 ID=1 不允许停用、删除或移除全部权限 | 违反则抛出 `IllegalStateException`。 |
| SEC-05 | 角色删除 | 检查无关联的未删除用户 | 有关联用户则拒绝。 |
| SEC-06 | 权限分配 | 请求的权限集合必须在 `PermissionCatalog` 登记；新增权限不能超出操作者已持有的权限范围 | 未登记或超范围则抛出 `PermissionGrantDeniedException`（403）。 |
| SEC-07 | 默认管理员账号 | 用户 ID=1 不能停用、不能删除、不能移除管理员角色 | 违反则拒绝。 |
| SEC-08 | 用户删除 | 不能删除默认管理员（ID=1）或当前登录账号；采用逻辑删除（`deleted=TRUE`） | 违反则拒绝。 |
| SEC-09 | 用户停用/删除 | 同步禁用关联的 `service_callers` | 关联调用方被停用。 |
| SEC-10 | 密码重置 | 密码须满足密码策略；重置后刷新 `security_version` 并标记 `must_change_password=TRUE` | 现有会话在下次请求时因版本不匹配而失效。 |
| SEC-11 | 菜单管理 | 系统管理目录（ID=9）、菜单管理入口（ID=94）和权限管理入口不可删除或移出系统管理下 | 违反则拒绝。 |
| SEC-12 | 菜单路由 | M 类型路由以 `/` 开头且全局唯一；D 类型只能作为系统管理根目录 | 重复或非法则拒绝。 |
| SEC-13 | 用户导入 | CSV 最多 500 行；逐行创建用户，成功行保留，失败行收集错误 | 非原子批量，成功与失败行可能同时存在。 |
| SEC-14 | 在线会话踢出 | 通过 `SessionRegistry` 使会话立即失效并从内存在线列表移除 | 目标会话下次请求被拒绝。 |

#### 3.X.5 模块交互与时序

```mermaid
sequenceDiagram
    participant U as 系统管理页面
    participant C as OrganizationController
    participant S as OrganizationService
    participant AC as AccountCredentials
    participant OS as OnlineSessions
    participant AL as AuditLog
    participant DB as 平台数据库
    U->>C: 管理操作（部门/角色/用户/菜单/权限/审计）
    C->>S: 委托业务处理
    S->>DB: 获取组织锁 FOR UPDATE
    S->>DB: 校验并写入
    DB-->>S: 写入结果
    S-->>C: 返回结果
    alt 密码重置或启停
        C->>AC: resetPassword / setEnabled
        AC->>DB: 更新用户安全版本
    end
    alt 踢出会话
        C->>OS: remove(sessionId)
    end
    C->>AL: success(auth, action, objectType, objectId)
    AL->>DB: INSERT audit_events
    C-->>U: 返回响应
```

说明：
- 所有变更操作通过 `OrganizationService` 在事务内执行，事务由控制器方法上的 `@Transactional` 管理。
- 审计记录在存储调用成功后由控制器写入；审计与业务变更在同一控制器事务内。
- 密码重置和启停由 `AccountCredentials` 独立处理，刷新 `security_version` 使现有会话失效。
- 在线会话列表维护在 `OnlineSessions` 内存结构中，进程重启后丢失。
- 快照查询（`GET /api/organization`）不获取组织锁，按权限过滤直接读取。

#### 3.X.6 状态及流转

| 当前状态 | 触发事件 | 转移条件 | 目标状态 | 副作用 |
|---|---|---|---|---|
| 用户启用 | 停用操作 | 操作者具有 `system.user.set_status` 权限 | 用户停用 | 刷新 `security_version`；同步停用关联 `service_callers`。 |
| 用户停用 | 启用操作 | 操作者具有 `system.user.set_status` 权限 | 用户启用 | 刷新 `security_version`。 |
| 用户存在 | 删除操作 | 非默认管理员且非当前登录账号 | 逻辑删除（`deleted=TRUE`, `enabled=FALSE`） | 清除角色关联；停用关联 `service_callers`；刷新 `security_version`。 |
| 部门启用 | 停用操作 | 子树无启用子部门且无在职用户 | 部门停用 | 更新 `enabled=FALSE`。 |
| 角色存在 | 删除操作 | 非默认管理员角色且无关联用户 | 角色不存在 | 清除 `user_roles`、`role_permissions`、`role_menus`。 |

部门、用户、角色和菜单本身没有独立的有限状态机。用户存在性变化（启用/停用/逻辑删除）和部门启停是主要的状态转移。状态流转图不适用，因为上述变化是属性修改而非持久化状态枚举的推进。

#### 3.X.7 数据访问与一致性

| 设计项 | 实际实现 |
|---|---|
| 读取 / 写入表 | 读取：`departments`、`users`、`roles`、`user_roles`、`role_permissions`、`role_menus`、`menus`、`permission_catalog`、`audit_events`、`platform_settings`、`service_callers`。写入：上述表（除 `permission_catalog`）及 `audit_events`。 |
| 事务边界与传播 | 控制器变更方法声明 `@Transactional`；存储层通过 `TransactionTemplate` 获取组织锁并执行写入。审计写入在控制器事务内。查询操作不声明事务。 |
| 并发控制 | 所有变更操作通过 `SELECT ... FROM platform_settings WHERE setting_key='internal.organization.lock' FOR UPDATE` 串行化（单节点部署）。ID 生成使用 `MAX(id)+1`。用户名字段有唯一约束。 |
| 幂等机制 | 未发现请求级幂等键；重复新增可能因唯一约束返回冲突错误。 |
| 数据删除与恢复 | 用户删除为逻辑删除（`deleted=TRUE`）；部门、角色、菜单删除为物理删除，删除角色时级联清除关联表。未发现回收站或恢复接口。 |

#### 3.X.8 异常与边界场景

| 异常场景 | 实际触发条件 | 处理逻辑 | 错误码 / 提示 | 数据影响 |
|---|---|---|---|---|
| 参数校验失败 | 名称为空或超长、角色标识格式非法、密码不满足策略、部门不存在、菜单路由重复等 | 抛出 `IllegalArgumentException` | HTTP 400，响应包含 `error` 字段 | 不写入目标资源。 |
| 业务状态冲突 | 停用仍有子部门或用户的部门、删除有关联用户的角色、停用/删除默认管理员角色或账号、菜单形成环 | 抛出 `IllegalStateException` | HTTP 409，响应包含 `error` 字段 | 不写入目标资源。 |
| 权限越界 | 尝试授予操作者未持有的权限、无 `assign_roles` 权限时分配角色 | 抛出 `PermissionGrantDeniedException` | HTTP 403，响应包含 `error` 字段 | 不写入目标资源。 |
| 唯一约束冲突 | 用户名、角色标识或菜单路由已存在 | 抛出 `DataIntegrityViolationException` | HTTP 409，提示"名称、账号或路由已存在，或数据仍有关联" | 不写入目标资源。 |
| 审计写入失败 | 审计 INSERT 异常 | 异常向上传播，控制器事务回滚 | HTTP 500 或框架默认 | 业务变更与审计一起回滚。 |
| 导入文件格式或内容异常 | 空文件、超过 500 行、列数不足、密码策略不满足或部门不存在 | 逐行捕获异常并收集错误 | 响应包含 `created` 和 `errors`（行号及原因） | 成功行保留，失败行不写入。 |
| 踢出不存在的会话 | `SessionRegistry` 查无此 sessionId | 抛出 `IllegalArgumentException` | HTTP 400，提示"会话不存在或已离线" | 无数据变更。 |

#### 3.X.9 关联设计与验证

| 关联类型 | 编号 / 名称 | 说明 |
|---|---|---|
| 接口 | API-ORG-SNAPSHOT（`GET /api/organization`）、API-106C78F3（审计查询）、API-FC852C4C（审计目录）、API-AFE363BF（审计导出）、API-3DFD079D / API-CC6681AB / API-A3016B00 / API-E50F4B30（部门 CRUD）、API-45E3C294 / API-73505A05 / API-1D071945 / API-B3DBC3D6 / API-33476228（角色 CRUD 及权限分配）、API-37E9C294 / API-55F3510D / API-8A8617BD / API-E7255FF3 / API-C7EAFC76 / API-6EA7A64A / API-DEA9F538 / API-D137F9C8（用户 CRUD 及角色/启停/密码/导出/导入）、API-A3EE96EC / API-A20C5420 / API-32DD0CE7（菜单 CRUD）、API-1F80FE66 / API-AF844FDD（在线会话及踢出） | 接口清单见第 05 册第 3 章。 |
| 数据表 | `departments`、`users`、`roles`、`user_roles`、`role_permissions`、`role_menus`、`menus`、`permission_catalog`、`audit_events`、`platform_settings` | 数据结构见第 04 册。 |
| 页面 | PAGE-SECURITY | 系统管理页面，包含部门、角色、用户、菜单、权限和审计子页面。 |
| 测试 | `OrganizationServiceTest` | H2 内存数据库测试覆盖部门层级创建、环检测、角色权限分配、用户创建和密码策略校验；目标环境联调待验。 |

关键实现依据：`OrganizationController` 全部方法、`OrganizationService.createDepartment/updateDepartment/deleteDepartment/createRole/updateRole/deleteRole/setPermissions/createUser/updateUser/setRoles/deleteUser/createMenu/updateMenu/deleteMenu/snapshot/navigation/importUsers`、`AccountCredentials.resetPassword/setEnabled`、`AuditLog.success/failure/list/count/listAll`、`OnlineSessions.register/remove/list`、`PasswordPolicy.validate`、`PermissionCatalog.codes()`、`AuditCatalog.actions/objectTypes/results`。H2 自动测试部分覆盖核心校验路径，目标环境运行验证尚未完成。
