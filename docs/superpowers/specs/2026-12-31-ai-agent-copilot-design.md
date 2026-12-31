# DataSphere 全局 AI Agent 助手设计规格说明书

| 文档属性 | 内容 |
| --- | --- |
| 文档状态 | 已完成设计审查草稿，待用户最终确认 |
| 编制日期 | 2026-12-31 |
| 对应基线 | `main`（Flyway 当前最新 `V57`，本功能新增 `V58__agent_copilot.sql`） |
| 引擎底座 | Spring AI Alibaba `1.1.x`（`ReactAgent` / `HumanInTheLoopHook`）+ 自研平台适配层 |
| 交互形态 | 形态 D：右下角悬浮机器人入口 + 顶栏/`Ctrl+K` 唤起 + 宽抽屉 / 左右分屏一键切换 |

---

## 1. 背景与目标

### 1.1 背景

数据治理平台（DataSphere）目前已具备数据资产、数据处理、数据服务、BI 分析（数据集 / 仪表板 / 数据大屏）、智能问数和系统管理六大模块，并在 `askdata` 模块中沉淀了 `askdata_models` 模型管理表与 OpenAI 兼容模型客户端。在此基础上，用户希望增加一个**全局常驻、具备通用 Agent 执行能力的 AI 小机器人**，能够通过自然语言直接协助操作当前系统中的各类功能（例如整理并批量导入 Excel 到数据字典、查删字典、创建/修改 BI 数据大屏草稿与图表等）。

### 1.2 核心目标

1. **通用 Agent 自主执行能力**：基于 ReAct / Function Calling 多步推理循环，自主拆解复杂任务并跨模块连续调用工具，而非写死几个固定意图分支。
2. **新模块零改造可扩展**：采用 Spring Bean SPI 工具注册中心 + 两级域路由机制。未来平台新增任何业务模块，只需实现 `PlatformAgentTool` 接口并注册为 Spring Bean，AI 助手启动后即可自动感知并在权限允许时调用。
3. **严格的用户级隔离**：个人会话、消息历史、上传文件（Excel / CSV）、运行态任务、高危待确认动作均强绑定当前登录 `user_id`；每次运行拥有独立执行上下文与 RBAC 权限快照，绝不越权或串号。
4. **分级安全确认**：兼顾效率与安全——只读查询自动执行，普通写/草稿操作直接执行并反馈结果卡片，高危/批量/发布操作强制挂起并展示预览确认卡片，用户点击「确认」后方可落库。
5. **复用现有模型配置**：默认直接复用「智能问数 → 模型管理」（`askdata_models`）中的对话模型，无需用户重复填写 API Key。

---

## 2. 总体架构与技术选型

### 2.1 技术选型对比与结论

| 方案 | 优势 | 局限 | 结论 |
| --- | --- | --- | --- |
| **Spring AI Alibaba `1.1.x` + 自研平台适配层** | 与 Spring Boot `3.5.8` / Java 17+ 原生兼容；内置 `ReactAgent`、`StateGraph`、`HumanInTheLoopHook`（挂起审批与断点续跑）；未来可扩展多 Agent 协同与 MCP | 需新增 `DynamicChatModelFactory` 动态读取 `askdata_models`、替换默认内存 `MemorySaver` 为 MySQL 持久化 | **采纳** |
| 纯轻量自研 Agent 循环 | 零新框架依赖、包体更小 | 需自研 ReAct 调度、挂起快照与恢复状态机，后续做多 Agent 易重复造轮子 | 不采纳 |
| 独立外部 MCP Server 进程 | 跨语言复用友好 | 需额外维护多进程、端口与鉴权透传，增加单实例 Docker 部署复杂度 | 仅作为未来可选扩展适配器 |

### 2.2 工具扩展机制对比与结论

| 方案 | 说明 | 结论 |
| --- | --- | --- |
| **Spring Bean SPI + 两级域路由** | 业务动作实现统一 `PlatformAgentTool` 接口并标注 `@Component`，启动时自动注册；运行时先按权限与意图选域，再将对应 Tool 转为 `ToolCallback` | **采纳** |
| Controller 注解反射暴露 | 反射扫描 REST 方法自动暴露给 LLM | 不采纳（易误暴露内部接口、参数语义对 LLM 不友好、难做批量预览与确认） |

### 2.3 六大支柱分层架构

1. **前端交互层（形态 D）**：右下角悬浮机器人气泡 + 顶栏 `✦ AI 助手` 入口 + `Ctrl+K` 快捷键；支持「关闭 / 420px 宽抽屉 / 左右分屏协同（不遮挡画布）」三态切换；内置可折叠个人会话管理侧栏；通过 `agent-bridge.js` 与当前业务页面双向感知和局部刷新。
2. **REST & SSE 通信层（`/api/agent/**`）**：复用 Spring Security 会话认证与 CSRF 保护，流式推送思考、工具轨迹、确认卡片、正文增量与前端联动动作。
3. **Agent 运行引擎层（`agent.runtime`）**：每次运行创建独立异步线程 + `AgentRunContext`，动态构建 `OpenAiChatModel` 并组装 `ReactAgent` + `HumanInTheLoopHook` + MySQL `CheckpointSaver`。
4. **可扩展 Tool SPI 与路由层（`agent.spi`）**：`AgentToolRegistry` 自动发现工具 Bean，`AgentDomainRouter` 按用户 RBAC 权限与意图进行两级过滤路由。
5. **会话、文件与审计层（`agent.session` / `agent.file`）**：管理会话生命周期、长对话摘要压缩、用户隔离的 Excel/CSV 解析（Apache POI）与平台审计日志写入。
6. **数据存储层（MySQL `V58` 新增 5 表）**：`agent_sessions`、`agent_messages`、`agent_runs`、`agent_pending_actions`、`agent_attachments`。

---

## 3. 后端模块划分与可扩展 Tool SPI

### 3.1 包结构（`com.example.governance.agent`）

与现有 `askdata`、`bi`、`assets`、`organization` 平级隔离，避免循环依赖：

- `agent.runtime`
  - `DynamicChatModelFactory`：从 `askdata_models` 读取用户选定或默认启用的对话模型，实时解密 API Key 并构造 `OpenAiChatModel`（按模型 ID + 更新时间戳缓存，避免重复创建）。
  - `AgentExecutionEngine`：组装并执行 `ReactAgent`、`HumanInTheLoopHook` 和 `MysqlCheckpointSaver`；维护活跃运行句柄 `Map<Long, CancelToken>` 支持单独取消运行。
  - `AgentRunContext`：不可变单次运行上下文，包含 `runId`、`sessionId`、`userId`、`username`、RBAC 权限集合快照 `Set<String> permissions`、`pageContext`（当前页面与资源 ID）。
  - `MysqlCheckpointSaver`：实现 Spring AI Alibaba Graph 的 Checkpoint 持久化接口，将挂起状态快照存入 `agent_runs.checkpoint_json`，支持服务重启后继续审批恢复。
- `agent.spi`
  - `PlatformAgentTool`：统一工具插件接口。
  - `AgentToolRegistry`：启动时自动收集所有 `PlatformAgentTool` Spring Bean，校验工具名全局唯一与 Schema 合法性。
  - `AgentDomainRouter`：两级域路由——第一级根据用户权限过滤可用工具并按问题意图挑选相关域（最多加载 2–3 个域 + `core`/`file` 基础域），第二级将候选 `PlatformAgentTool` 包装为 Spring AI `ToolCallback`。
- `agent.session`
  - `AgentSessionController`：会话 CRUD、消息查询、流式对话触发、运行取消与确认决策接口。
  - `AgentSessionStore` / `AgentMessageStore` / `AgentRunStore` / `AgentPendingActionStore`：全量持久化访问层，所有查询与更新 SQL 强制包含 `WHERE user_id = ?`。
  - `ContextWindowCompactor`：当历史消息估算 Token 超过模型预算的 70% 时，自动对早期轮次生成摘要写入 `agent_sessions.summary_text`，近期轮次保留原文。
- `agent.file`
  - `AgentAttachmentController`：处理 Excel / CSV 上传（上限 20MB），按 `{agentUploadDir}/{userId}/{uuid}.{ext}` 隔离落盘，写入 `agent_attachments` 并返回解析元数据（工作表列表、表头列名、总行数、前 3 行样本）。
  - `ExcelInspectionService`：基于 Apache POI 流式解析 `.xlsx/.xls` 及 UTF-8/GBK `.csv`，支持字段类型推断、空白行清洗、重复值检测，并由定时任务自动清理过期附件文件。
- `agent.tools.*`
  - `tools.core`：通用导航与页面联动工具（`ui.navigate`、`ui.refresh`）。
  - `tools.file`：附件检查与分批读取工具（`file.inspect_excel`、`file.read_rows`）。
  - `tools.assets`：数据源、数据字典、数据对象与主数据工具。
  - `tools.bi`：BI 数据集、仪表板与数据大屏工具。
  - `tools.system`：部门、角色、用户与审计日志工具。

### 3.2 `PlatformAgentTool` SPI 接口契约

任何未来新增模块只需新增一个 `@Component` 类实现以下契约即可接入 AI 助手：

```java
public interface PlatformAgentTool {
    String name();                         // 全局唯一工具名，如 "dict.batch_import"
    String domain();                       // 业务域标识，如 "assets" / "bi" / "system"
    String description();                  // 面向 LLM 的清晰用途与适用场景说明
    String inputSchemaJson();              // JSON Schema 参数定义
    Set<String> requiredPermissions();     // 所需 RBAC 权限点，空集表示仅需 agent.copilot.use
    RiskLevel riskLevel();                 // READ / WRITE / HIGH_RISK
    ToolPreview preview(JsonNode args, AgentRunContext ctx);   // HIGH_RISK 必实现：生成预览表与影响说明
    ToolResult execute(JsonNode args, AgentRunContext ctx);    // 调用既有业务 Service 执行真实逻辑
}
```

接入约定：
1. **禁止提权**：工具内部不得绕过现有业务 Service 的校验逻辑；若用户缺少 `requiredPermissions()` 中任一权限，该工具不会注入 LLM 上下文，且在 `execute` 前会被二次校验拦截。
2. **结构化输出**：`ToolPreview` 统一包含 `title`、`summary`、`columns`、`rows`、`warnings`；`ToolResult` 统一包含 `ok`、`summary`、`data`、`uiActions`（如 `refresh: "dictionary"` 或 `navigate: { page: "bi-screens", id: 4 }`）。
3. **审计打标**：所有 `WRITE` 与 `HIGH_RISK` 工具执行完毕后，统一通过平台审计服务写入 `audit_events`，事件来源标注 `AI_AGENT` 并附带 `sessionId`、`runId`、`toolName` 与参数摘要（敏感字段自动脱敏）。

---

## 4. 用户隔离、并发控制与分级确认状态机

### 4.1 用户级隔离策略

- **数据隔离**：`agent_sessions`、`agent_messages`、`agent_runs`、`agent_pending_actions`、`agent_attachments` 五表全部包含 `user_id NOT NULL` 字段与索引；Service 与 Store 层强制以当前认证会话获取的 `userId` 作为过滤条件，拒绝任何跨用户访问并返回 `403`。
- **运行态隔离**：每次对话运行在独立的异步执行线程中持有独立的 `AgentRunContext` 对象，不共享任何静态或单例可变状态；SSE 推送流按 `runId` 独立维护。
- **文件隔离**：上传文件按 `userId` 分目录存放，仅允许文件归属用户通过 `attachmentId` 读取，严禁接收前端传入的任意文件路径以防止路径穿越。
- **会话并发锁**：同一 `sessionId` 同一时刻仅允许存在 1 个 `RUNNING` 状态运行；若前端重复提交，返回 `409 Conflict` 并提示「当前会话正在执行中，请等待完成或先点击停止」。

### 4.2 分级确认与 `HumanInTheLoopHook` 状态机

| 风险等级 | 典型操作 | 执行方式 |
| --- | --- | --- |
| `READ` | 查询列表/详情、解析 Excel、查重、读取大屏配置、查看审计日志 | 自动执行，流式折叠展示工具调用步骤 |
| `WRITE` | 新增/编辑单条字典、新增/编辑 BI 数据集、仪表板或大屏草稿增删图表与切换主题 | 直接执行，输出执行结果卡片 + 一键跳转/刷新按钮 |
| `HIGH_RISK` | 删除、停用、批量导入 Excel（≥ 2 条）、正式发布仪表板/大屏 | 挂起运行 → 生成预览快照写入 `agent_pending_actions`（15 分钟有效）→ 推送 `confirm_required` 卡片 → 用户点击「确认」或「取消」后经 `HumanInTheLoopHook` 恢复续跑 |

状态流转：
- `agent_runs.status`：`RUNNING` → `WAITING_CONFIRM` → `RUNNING` → `COMPLETED`（异常或取消进入 `FAILED` / `CANCELLED`）。
- `agent_pending_actions.status`：`PENDING` → `APPROVED` → `EXECUTED`（或 `REJECTED` / `EXPIRED`）。
- **幂等与二次校验**：提交 `POST /api/agent/pending-actions/{actionId}/decision` 时，使用数据库条件更新（`WHERE id = ? AND user_id = ? AND status = 'PENDING' AND expires_at > NOW()`）防止并发双击重复执行，并重新核验用户当前 RBAC 权限是否仍有效。

---

## 5. 首期工具域清单与 Excel 批量导入流程

### 5.1 首期工具域

| 域（`domain`） | 工具名示例 | 风险等级 | 核心能力 |
| --- | --- | --- | --- |
| `core` | `ui.navigate`, `ui.refresh` | `READ` | 引导前端跳转目标页面或触发当前画布/列表刷新 |
| `file` | `file.inspect_excel`, `file.read_rows` | `READ` | 读取用户上传的 Excel/CSV 工作表、表头、样本与类型推断 |
| `assets` | `datasource.list`, `datasource.test` | `READ` | 查询数据源与连通性测试 |
| `assets` | `dict.search`, `dict.list_dirs` | `READ` | 查询字典目录与条目（含查重检索） |
| `assets` | `dict.create`, `dict.update` | `WRITE` | 新增或修改单条数据字典 |
| `assets` | `dict.batch_import`, `dict.delete` | `HIGH_RISK` | 清洗查重后批量导入 Excel 字典 / 删除字典条目 |
| `assets` | `object.list`, `object.preview`, `object.register` | `READ` / `WRITE` | 查询/预览数据对象、登记物理表 |
| `assets` | `masterdata.query`, `masterdata.create`, `masterdata.update` | `READ` / `WRITE` | 按条件查询与维护主数据记录 |
| `bi` | `bi.dataset.list`, `bi.dataset.get`, `bi.dataset.create` | `READ` / `WRITE` | 查询数据集字段与新建/编辑 BI 数据集 |
| `bi` | `bi.dashboard.list`, `bi.dashboard.get`, `bi.dashboard.create_draft`, `bi.dashboard.upsert_chart` | `READ` / `WRITE` | 浏览仪表板、新建草稿、添加/修改图表与切换主题 |
| `bi` | `bi.dashboard.publish`, `bi.dashboard.delete` | `HIGH_RISK` | 发布或删除仪表板 |
| `bi` | `bi.screen.list`, `bi.screen.get`, `bi.screen.create_draft`, `bi.screen.upsert_widget`, `bi.screen.set_theme` | `READ` / `WRITE` | 浏览大屏、新建草稿、增删改图表与科技装饰组件、切换 8 套内置主题 |
| `bi` | `bi.screen.publish`, `bi.screen.delete` | `HIGH_RISK` | 发布或删除数据大屏 |
| `system` | `system.dept.list`, `system.role.list`, `system.user.list`, `system.audit.search` | `READ` | 部门、角色、用户与审计日志查询 |
| `system` | `system.user.create`, `system.user.update` | `WRITE` | 新增用户、修改基础信息 |
| `system` | `system.user.disable`, `system.user.delete` | `HIGH_RISK` | 停用或删除用户账号 |

### 5.2 Excel 智能整理导入字典典型链路

1. 用户在抽屉中拖入 `物料属性字典_2026.xlsx`，前端调用 `POST /api/agent/attachments` 上传并获取 `attachmentId` 与基础表头摘要。
2. 用户发送指令：「帮我整理这份 Excel，检查重名后导入到基础数据目录」。
3. Agent 依次调用：
   - `file.inspect_excel` → 获取工作表结构与列名；
   - `file.read_rows` → 读取数据行并由模型映射为标准字典字段（标识、中文名、含义、类型、长度）；
   - `dict.list_dirs` + `dict.search` → 定位「基础数据」目录并与现有字典比对查重；
   - `dict.batch_import`（`HIGH_RISK`）→ 触发 `HumanInTheLoopHook` 挂起，生成包含「待新增 11 条 / 已存在跳过 1 条」的预览表格确认卡。
4. 用户点击卡片「确认导入 (11)」，后端验证归属、权限与未过期后恢复执行，调用字典 Service 批量落库、记录审计日志，并通过 `ui_action` 通知前端字典列表无刷新重载。

---

## 6. 数据模型设计（Flyway `V58__agent_copilot.sql`）

全部 5 张表遵循现有 MySQL 8 迁移规范（`utf8mb4`、显式索引）：

### 6.1 `agent_sessions`
| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | `BIGINT PK AUTO_INCREMENT` | 会话 ID |
| `user_id` | `BIGINT NOT NULL` | 归属用户 ID（索引 `idx_agent_sessions_user_time`） |
| `title` | `VARCHAR(120) NOT NULL` | 会话标题（首轮提问自动摘要，支持重命名） |
| `pinned` | `TINYINT(1) NOT NULL DEFAULT 0` | 是否置顶 |
| `model_id` | `BIGINT NULL` | 指定对话模型 ID（为空时使用系统默认模型） |
| `context_json` | `JSON NULL` | 最近关联的页面上下文（模块、资源 ID） |
| `summary_text` | `TEXT NULL` | 长对话历史摘要压缩文本 |
| `last_message_at` | `DATETIME NOT NULL` | 最后消息时间（用于排序） |
| `created_at` | `DATETIME NOT NULL` | 创建时间 |
| `updated_at` | `DATETIME NOT NULL` | 更新时间 |

### 6.2 `agent_messages`
| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | `BIGINT PK AUTO_INCREMENT` | 消息 ID |
| `session_id` | `BIGINT NOT NULL` | 所属会话 ID（索引 `idx_agent_messages_session`） |
| `user_id` | `BIGINT NOT NULL` | 归属用户 ID |
| `run_id` | `BIGINT NULL` | 所属运行 ID |
| `role` | `VARCHAR(20) NOT NULL` | `USER` / `ASSISTANT` / `TOOL` |
| `content` | `LONGTEXT NULL` | Markdown 正文内容 |
| `tool_calls_json` | `JSON NULL` | 工具调用轨迹（名称、耗时、脱敏参数、摘要） |
| `attachments_json` | `JSON NULL` | 关联附件元信息快照 |
| `cards_json` | `JSON NULL` | 富卡片快照（预览表、确认卡、结果跳转卡） |
| `token_usage_json` | `JSON NULL` | 输入/输出 Token 统计 |
| `created_at` | `DATETIME NOT NULL` | 创建时间 |

### 6.3 `agent_runs`
| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | `BIGINT PK AUTO_INCREMENT` | 运行 ID |
| `session_id` | `BIGINT NOT NULL` | 所属会话 ID（索引 `idx_agent_runs_session_status`） |
| `user_id` | `BIGINT NOT NULL` | 归属用户 ID |
| `status` | `VARCHAR(24) NOT NULL` | `RUNNING` / `WAITING_CONFIRM` / `COMPLETED` / `CANCELLED` / `FAILED` |
| `checkpoint_json` | `LONGTEXT NULL` | Spring AI Alibaba Graph 中断检查点快照 |
| `step_count` | `INT NOT NULL DEFAULT 0` | 已执行工具步数 |
| `error_message` | `VARCHAR(1000) NULL` | 失败原因摘要 |
| `started_at` | `DATETIME NOT NULL` | 开始时间 |
| `finished_at` | `DATETIME NULL` | 结束时间 |

### 6.4 `agent_pending_actions`
| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | `BIGINT PK AUTO_INCREMENT` | 待确认动作 ID |
| `run_id` | `BIGINT NOT NULL` | 关联运行 ID |
| `session_id` | `BIGINT NOT NULL` | 关联会话 ID |
| `user_id` | `BIGINT NOT NULL` | 归属用户 ID（索引 `idx_agent_pending_user_status`） |
| `tool_name` | `VARCHAR(120) NOT NULL` | 工具名称 |
| `risk_level` | `VARCHAR(20) NOT NULL` | `HIGH_RISK` |
| `args_json` | `LONGTEXT NOT NULL` | 执行参数快照 |
| `preview_json` | `LONGTEXT NOT NULL` | 预览表与风险说明快照 |
| `status` | `VARCHAR(20) NOT NULL` | `PENDING` / `APPROVED` / `REJECTED` / `EXPIRED` / `EXECUTED` |
| `idempotency_key` | `VARCHAR(64) NOT NULL UNIQUE` | 防重复提交幂等键 |
| `expires_at` | `DATETIME NOT NULL` | 过期时间（默认创建后 15 分钟） |
| `decided_at` | `DATETIME NULL` | 用户决策时间 |
| `created_at` | `DATETIME NOT NULL` | 创建时间 |

### 6.5 `agent_attachments`
| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | `BIGINT PK AUTO_INCREMENT` | 附件 ID |
| `session_id` | `BIGINT NULL` | 关联会话 ID |
| `user_id` | `BIGINT NOT NULL` | 归属用户 ID（索引 `idx_agent_attach_user_expire`） |
| `file_name` | `VARCHAR(255) NOT NULL` | 原始文件名 |
| `content_type` | `VARCHAR(120) NOT NULL` | MIME 类型 |
| `file_size` | `BIGINT NOT NULL` | 文件字节数 |
| `storage_path` | `VARCHAR(512) NOT NULL` | 服务端隔离相对路径 |
| `parsed_meta_json` | `JSON NULL` | 解析元数据（Sheet、列名、行数、前 3 行样本） |
| `expires_at` | `DATETIME NOT NULL` | 过期时间（默认 24 小时后由定时任务清理） |
| `created_at` | `DATETIME NOT NULL` | 上传时间 |

---

## 7. REST 与 SSE 接口契约

所有接口前缀 `/api/agent`，统一复用 Spring Security 登录态、CSRF 保护与权限校验（新增权限点 `agent.copilot.use`，在 `V58` 迁移中写入 `permission_catalog` 并默认授予管理员角色）。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `GET` | `/api/agent/tools` | 返回当前用户**有权限调用**的业务域与工具清单 |
| `GET` | `/api/agent/sessions` | 分页查询当前用户会话（支持 `keyword`、`page`、`size`） |
| `POST` | `/api/agent/sessions` | 新建会话（可选 `title`、`modelId`、`pageContext`） |
| `PATCH` | `/api/agent/sessions/{id}` | 重命名、置顶或切换会话模型 |
| `DELETE` | `/api/agent/sessions/{id}` | 删除会话并级联清理消息、运行记录与待确认项 |
| `GET` | `/api/agent/sessions/{id}/messages` | 加载会话消息流、工具轨迹与确认卡片最新状态 |
| `POST` | `/api/agent/attachments` | 上传 `.xlsx/.xls/.csv`（≤ 20MB），返回附件 ID 与解析摘要 |
| `POST` | `/api/agent/sessions/{id}/chat/stream` | 发起流式 Agent 对话（`text/event-stream`） |
| `POST` | `/api/agent/runs/{runId}/cancel` | 立即中断当前用户的指定运行 |
| `POST` | `/api/agent/pending-actions/{actionId}/decision` | 提交 `APPROVE`（可含微调参数）或 `REJECT` 决策并 SSE 续跑 |

### 7.1 SSE 事件类型

| 事件名 | 载荷示例 | 前端处理 |
| --- | --- | --- |
| `run_started` | `{ runId, sessionId }` | 切换发送按钮为「停止」 |
| `thinking_delta` | `{ delta }` | 追加流式思考摘要 |
| `tool_start` | `{ toolName, domain, label }` | 新增运行中的折叠步骤条 |
| `tool_result` | `{ toolName, ok, summary, elapsedMs }` | 更新步骤状态与耗时 |
| `confirm_required` | `{ actionId, toolName, riskLevel, preview, expiresAt }` | 渲染风险预览确认卡片并挂起 |
| `content_delta` | `{ delta }` | 流式追加 Markdown 回复正文 |
| `ui_action` | `{ type: 'refresh' \| 'navigate', target, id }` | 经 `agent-bridge.js` 通知当前页刷新或引导跳转 |
| `run_completed` | `{ runId, status, tokenUsage }` | 结束加载态，恢复输入框 |
| `run_error` | `{ runId, code, message }` | 展示可读错误提示与重试建议 |

---

## 8. 前端交互与页面双向联动（`frontend/src/agent/`）

挂载于 [App.vue](file:///d:/ai-agent/data-process/frontend/src/App.vue) 根外壳，确保任意业务页面均可随时唤起：

- **`AgentCopilotHost.vue`**：
  - 常驻右下角悬浮机器人 FAB（显示待确认徽标数量）、顶栏 `✦ AI 助手` 入口、`Ctrl+K` / `Cmd+K` 全局快捷键。
  - 管理 `closed / drawer / split` 三态：`drawer` 为 420px 右侧滑出抽屉（适合拖入 Excel 与查看预览表）；`split` 为左右分屏协同模式（`.workspace` 收缩让出右侧 390px 宽度，完全不遮挡大屏画布与列表）。
- **`AgentSessionSidebar.vue`**：
  - 可折叠的个人会话管理栏：支持关键词搜索、新建、置顶、重命名、单条删除、查看「待确认」角标。
- **`AgentChatPanel.vue`**：
  - 展示上下文标签（如「当前页面：数据大屏 · 智慧工厂监测中心」）、消息流（Markdown、折叠工具轨迹、Excel 附件芯片、预览表格、分级确认卡、执行结果跳转卡）、快捷指令推荐、拖拽上传 Excel/CSV 及「停止生成」按钮。
- **`agent-bridge.js`**：
  - 轻量事件总线，提供 `reportPageContext(ctx)`（由各业务页上报当前模块与选中对象 ID）与 `onUiAction(handler)`（订阅 `refresh` / `navigate` 事件触发无刷新局部重载）。

---

## 9. 错误处理、安全护栏与测试验证

### 9.1 安全与稳定性护栏

- **防死循环与资源保护**：单次 `run` 最多 10 轮工具调用、单工具执行超时 30s、整轮运行上限 180s；同会话严格禁止并发运行。
- **权限双重校验**：LLM 注入工具清单时按 RBAC 预过滤；工具执行前及确认决策恢复时再次实时校验 RBAC 权限，杜绝权限回收后仍被执行的风险。
- **模型兼容降级**：未配置对话模型时提示并附「前往模型管理」快捷按钮；若选定模型不支持原生 Function Calling，自动回退为结构化 JSON ReAct 协议解析。
- **敏感信息防护**：日志、消息轨迹与审计记录中自动掩码数据源密码、API Key、Bearer 服务密钥等敏感字段；`file` 工具严格限制在当前用户附件目录内。
- **优雅异常提示**：工具执行失败（如 SQL 语法错、重名冲突、目标库断连）将结构化错误信息回传 LLM，由 Agent 向用户解释原因并给出下一步修正建议，而非直接抛出堆栈。

### 9.2 测试与验收清单

- **后端单元测试（JUnit）**：
  - `AgentToolRegistry`：验证新 Bean 自动注册、重复工具名拒绝启动、按用户权限集过滤工具列表。
  - `AgentDomainRouter`：验证跨业务域问题路由与工具数量上限控制。
  - 用户隔离：模拟用户 A / B，验证跨用户读取/修改/删除会话、读取附件、提交他人 `pending_action` 均返回 `403`。
  - 确认状态机：验证 `HIGH_RISK` 工具正确挂起生成 `PENDING` 记录、`APPROVE` 恢复执行且幂等防重、`REJECT` 不落库、`EXPIRED` 拒绝执行。
  - `ExcelInspectionService`：验证 `.xlsx` / `.csv` 表头识别、类型推断、重复项检测与越界/超限拒绝。
- **前端单元测试**：
  - SSE 流事件增量解析与异常断流处理。
  - 风险确认卡 `PENDING / APPROVED / REJECTED / EXPIRED` 状态流转与按钮禁用。
  - `agent-bridge.js` 上下文上报与 `ui_action` 刷新事件分发。
- **端到端手工验收场景**：
  1. 在「数据字典」页面拖入含重复项的 Excel，验证清洗预览 → 确认导入 → 列表自动刷新 → 审计日志留痕。
  2. 指令删除带 `test` 的测试字典，验证弹窗确认 → 取消不删 / 确认删除成功。
  3. 在「智慧工厂」大屏页面切换至左右分屏模式，指令新增柱状图与切换主题，验证画布无遮挡且草稿实时更新。
  4. 切换两个不同权限账号，验证会话记录完全隔离且低权限账号无法调用高权限工具。
