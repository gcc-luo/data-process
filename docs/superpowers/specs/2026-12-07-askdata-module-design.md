# 「智能问数」模块设计说明书

## 1. 背景、目标与范围

### 1.1 建设目标
在 DataSphere 数据治理平台中新增一级导航菜单 **「智能问数」**（`askdata`），围绕企业日常自助取数与口径治理痛点，构建「**用 → 教 → 算 → 优**」四位一体的核心闭环能力：
- **用（智能问数）**：业务人员通过自然语言提问与多轮追问，实时生成只读 SQL、自动推荐 ECharts 可视化图表并流式输出数据结论；
- **教（知识库）**：数据管理员维护业务术语、标准问答 SQL（Few-Shot）、业务规则与参考文档，通过企业级 **Embedding 向量化 + BM25 词法 + RRF 融合 + Rerank 交叉精排** 提升 NL2SQL 准确率；
- **算（模型管理）**：通过 OpenAI 兼容协议统一接入云端（DeepSeek / 通义千问 / OpenAI / 智谱 / SiliconFlow 等）与内网离线模型（Ollama / vLLM / Xinference），完整覆盖 `CHAT`（对话）、`EMBEDDING`（向量）、`RERANK`（精排）三类模型；
- **优（问答日志）**：记录全员问数全链路审计与性能指标，支持用户点赞/点踩反馈及 Bad Case 一键沉淀为知识库标准 SQL 样例。

### 1.2 双轨数据底座策略
「智能问数」采用 **「BI 数据集 + 数据源直连」双轨支持**：
1. **优先基于 BI 数据集问数**：直接读取 `bi_datasets` 与 `bi_dataset_fields`（包含中文展示名 `display_name`、维度/指标分组 `field_group`、数据类型及计算字段 `expression`），大幅降低大模型理解表结构的成本，复用已有治理口径。
2. **同时支持直连数据源表问数**：允许用户在受权范围内选择已注册数据源（`data_sources`）及其中 1~10 张物理表/视图，满足探索性临时查数需求。

---

## 2. 菜单导航、RBAC 权限与前端路由

### 2.1 一级与二级菜单（Flyway `V54__askdata_module.sql`）
同步提供 PostgreSQL/H2 兼容脚本 `backend/src/main/resources/db/migration/V54__askdata_module.sql` 与 MySQL 8 脚本 `backend/src/main/resources/db/mysql/V54__askdata_module.sql`，位置排在 **BI报表（`sort_order=55`）之后、系统管理之前**，并默认向管理员角色（`role_id=1`）授予全部菜单访问权：

| 层级 | 菜单名称 | `menu_type` | `route_path` | `component` | `icon` | `sort_order` | 说明 |
| :--- | :--- | :---: | :--- | :--- | :--- | :---: | :--- |
| 一级 | **智能问数** | `D` | `/askdata` | `askdata` | `askdata` | `58` | 独立一级目录 |
| 二级 | **智能问数** | `M` | `/askdata/chat` | `askdata/chat` | `askdataChat` | `10` | 对话分析工作台（默认首屏） |
| 二级 | **知识库** | `M` | `/askdata/knowledge` | `askdata/knowledge` | `askdataKnowledge` | `20` | 四类知识管理、向量索引与召回调试 |
| 二级 | **模型管理** | `M` | `/askdata/models` | `askdata/models` | `askdataModel` | `30` | 对话 / 向量 / 精排模型接入与测试 |
| 二级 | **问答日志** | `M` | `/askdata/logs` | `askdata/logs` | `askdataLog` | `40` | 全员审计、监控指标与反馈沉淀闭环 |

### 2.2 细粒度 RBAC 权限码（`permission_catalog`）
紧接 BI 模块（`sort_order` 601–615），从 `701` 起注册 4 个子模块共 **16 个细粒度权限码**，默认授予 `role_id=1`：

| 模块编码 (`module_code`) | 模块名称 | 权限编码 (`permission_code`) | 动作说明 | `sort_order` |
| :--- | :--- | :--- | :--- | :---: |
| `askdata.chat` | 智能问数 | `askdata.chat.use` | 发起自然语言提问、多轮追问与会话管理 | 701 |
| `askdata.chat` | 智能问数 | `askdata.chat.export` | 导出问数结果（CSV / Excel） | 702 |
| `askdata.knowledge` | 问数知识库 | `askdata.knowledge.read` | 查看知识目录、条目及执行召回调试 | 703 |
| `askdata.knowledge` | 问数知识库 | `askdata.knowledge.create` | 新增知识目录与知识条目 | 704 |
| `askdata.knowledge` | 问数知识库 | `askdata.knowledge.update` | 编辑知识条目、启停与重建向量索引 | 705 |
| `askdata.knowledge` | 问数知识库 | `askdata.knowledge.delete` | 删除知识目录与条目（含批量删除） | 706 |
| `askdata.knowledge` | 问数知识库 | `askdata.knowledge.import` | 导入参考文档并触发自动切片索引 | 707 |
| `askdata.model` | 问数模型管理 | `askdata.model.read` | 查看模型配置与测试状态 | 708 |
| `askdata.model` | 问数模型管理 | `askdata.model.create` | 新增模型配置 | 709 |
| `askdata.model` | 问数模型管理 | `askdata.model.update` | 修改模型、启停与切换默认模型 | 710 |
| `askdata.model` | 问数模型管理 | `askdata.model.delete` | 删除模型配置 | 711 |
| `askdata.model` | 问数模型管理 | `askdata.model.test` | 执行模型连通性测试 | 712 |
| `askdata.log` | 问答日志 | `askdata.log.read` | 查看全员问答审计日志与统计指标 | 713 |
| `askdata.log` | 问答日志 | `askdata.log.feedback` | 对日志反馈进行标记处理（忽略/完成） | 714 |
| `askdata.log` | 问答日志 | `askdata.log.promote` | 将日志问答一键沉淀为知识库标准 SQL 样例 | 715 |
| `askdata.log` | 问答日志 | `askdata.log.delete` | 删除或批量清理问答日志 | 716 |

### 2.3 前端菜单图标与路由接入
- **图标注册**：在 [menu-icons.js](file:///d:/ai-agent/data-process/frontend/src/menu-icons.js) 的 `menuIconPaths` 与 `labels` 中新增 `askdata`、`askdataChat`、`askdataKnowledge`、`askdataModel`、`askdataLog` 五组线性 SVG 路径，风格与现有 `bi`、`dictionary` 等保持 24×24 统一线框规范。
- **路由分发**：在 [App.vue](file:///d:/ai-agent/data-process/frontend/src/App.vue) 中引入 `frontend/src/askdata/` 下四个视图组件，新增 `v-else-if="section === 'askdata'"` 分支，按 `groupPages.askdata` 映射：
  - `knowledge` → `AskDataKnowledge.vue`
  - `models` → `AskDataModels.vue`
  - `logs` → `AskDataLogs.vue`
  - 默认（`chat`）→ `AskDataChat.vue`

---

## 3. 后端模块架构与已有能力复用边界

### 3.1 后端包结构
在 `backend/src/main/java/com/example/governance/` 下新增独立顶层包 `askdata`，按单一职责拆分 6 个子包，各子包通过明确的 Java 接口协作，避免出现大泥球类：

- `com.example.governance.askdata.model`
  - `AskDataModelStore`：模型配置的 CRUD、默认模型唯一性维护与密钥加密持久化。
  - `AskDataModelClient`：基于 `java.net.http.HttpClient` 实现标准 OpenAI 兼容 `/v1/chat/completions`（含 SSE 流式读取）、`/v1/embeddings` 与 `/v1/rerank` 调用。
  - `AskDataModelController`：提供 `/api/askdata/models/**` REST API 与 `AuditLog` 记录。
- `com.example.governance.askdata.knowledge`
  - `AskDataKnowledgeDirStore`：知识目录树存储（参考 `TaskDirectoryStore` / `BiDatasetGroupStore` 防环与同级重名校验）。
  - `AskDataKnowledgeStore`：四类知识条目及切片的事务性读写、索引状态更新与批量操作。
  - `DocumentChunker`：参考文档按标题/段落与 `chunk_size`（默认 500 字符）/`chunk_overlap`（默认 80 字符）切分，兼容 Markdown、TXT 及纯文本抽取。
  - `AskDataKnowledgeController`：提供 `/api/askdata/knowledge/**` 与 `/api/askdata/knowledge/dirs/**` REST API。
- `com.example.governance.askdata.rag`
  - `VectorIndexStore`：向量索引抽象接口，默认实现 `InMemoryVectorIndexStore`（按模型维度与作用域索引，启动懒加载，知识增删改实时增量同步；预留 pgvector / Milvus / Qdrant 外部扩展实现）。
  - `SparseBm25Retriever`：中文二元/词元分词 + 同义词扩展 + BM25 词法打分器。
  - `AskDataRagPipeline`：串联「作用域预过滤 → Dense 向量召回 + Sparse BM25 召回 → RRF 融合 → Rerank 精排 → 阈值截断」并输出全链路打分明细（同时服务真实问数与「召回测试」调试接口）。
- `com.example.governance.askdata.engine`
  - `AskDataSchemaResolver`：双轨 Schema 解析器——读取 BI 数据集字段语义或数据源表结构（含表/列注释与样本类型），裁剪生成紧凑 DDL/Schema 上下文。
  - `AskDataSqlValidator`：基于项目已引入的 **JSqlParser** 校验生成的 SQL，确保只读单语句与安全限流。
  - `AskDataQueryExecutor`：执行层路由器——BI 数据集复用 `BiDatasetStore` / `BiQueryEngine` 执行（支持单源与 Calcite 联邦数据集）；数据源直连复用 `ExecutionDataSourceProvider.get(sourceId)` 执行受控只读 JDBC 查询。
  - `ChartRecommender`：根据查询结果列类型（时间/文本维度、数值指标、行数列数）自动推荐 `KPI` / `LINE` / `BAR` / `PIE` / `TABLE` 及 ECharts 配置元数据。
- `com.example.governance.askdata.chat`
  - `AskDataSessionStore`：会话与消息记录存储。
  - `AskDataChatOrchestrator`：编排「多轮意图改写 → RAG 召回 → Schema 组装 → NL2SQL 生成 → 安全校验 → 执行（报错自动纠错 1 次）→ 流式总结推送」。
  - `AskDataChatController`：提供会话 CRUD、SSE 流式提问 `/api/askdata/chat/stream`、反馈提交与 Excel/CSV 导出。
- `com.example.governance.askdata.log`
  - `AskDataLogStore` & `AskDataLogController`：聚合问答审计日志检索、今日统计 KPI、点踩反馈状态流转与「一键沉淀到知识库」。

### 3.2 平台已有组件复用与安全边界
- **密钥加密**：模型 `api_key` 直接复用 `com.example.governance.assets.CredentialCipher` 进行 AES 加密落库；返回前端时统一脱敏（如 `sk-****1234`），编辑提交空字符串保持原密钥不变。
- **数据源与元数据**：复用 `DataSourceStore`、`DatabaseInspector` 与 `ExecutionDataSourceProvider`，`askdata` 包严禁自行建立绕过平台凭证管理的裸连接或缓存明文数据库密码。
- **删除保护**：复用/对齐引用校验习惯，删除知识目录时若存在下级目录或绑定条目返回 `409 Conflict` 并提示先迁移或清空。
- **审计日志**：模型变更、知识库变更、问答日志清理与沉淀操作统一写入平台 `AuditLog`。

---

## 4. 企业级知识库与 RAG 检索引擎设计

### 4.1 四类知识语义模型
| `item_type` | 页面 Tab 名称 | 核心维护字段 | 参与 RAG 检索与注入方式 |
| :--- | :--- | :--- | :--- |
| `TERM` | 业务术语与口径 | 术语名、同义词列表（`synonyms_json`）、口径定义/公式 | 标题 + 同义词 + 口径拼装切片向量化；召回后注入 Prompt「业务术语与字段映射」段 |
| `SQL_EXAMPLE` | 标准问答 SQL（Few-Shot） | 标准自然语言问法、标准 SQL（支持试跑校验）、说明备注 | 对标准问法向量化与分词；召回后以 Few-Shot Q&A 对形式注入 Prompt，准确率提升最显著 |
| `RULE` | 业务规则与约束 | 规则名称、约束内容（默认过滤、时间口径、口径禁忌） | 标题 + 规则正文切片；召回后注入 Prompt「必须遵守的业务约束」段 |
| `DOCUMENT` | 参考文档切片 | 文档标题、正文/导入文档（Markdown/TXT/文档抽取）、`chunk_size`、`chunk_overlap` | 自动切分为多个 Chunk 写入 `askdata_knowledge_chunks` 并逐片生成 Embedding；召回最相关片段 |

### 4.2 多路召回 + Rerank 精排流水线
1. **作用域预过滤**：仅保留 `enabled = TRUE` 且符合以下作用域之一的条目：
   - `scope_type = 'GLOBAL'`；
   - 或与当前问数目标精确匹配（`scope_type = 'BI_DATASET'` 且 `scope_id = targetId`，或 `scope_type = 'DATA_SOURCE'` 且 `scope_id = targetId`）。
2. **双路召回（并发执行）**：
   - **Dense 向量召回**：使用当前默认 `EMBEDDING` 模型将改写后的问题向量化，在 `VectorIndexStore` 中计算余弦相似度，取 **Top 20**。
   - **Sparse 词法召回**：对问题与同义词执行分词，利用 `SparseBm25Retriever` 评分，取 **Top 20**。
3. **RRF 融合去重**：采用倒数排名融合公式 $\text{score}(d) = \sum_{r \in \{\text{dense}, \text{sparse}\}} \frac{1}{60 + \text{rank}_r(d)}$，合并并按 `item_id` 控制单文档最大连续片段数后取 **Top 15** 候选。
4. **Rerank 交叉精排**：将用户问题与 15 条候选切片文本发送至默认 `RERANK` 模型 `/v1/rerank`，按精排得分降序排列，过滤掉低于模型 `score_threshold`（默认 `0.35`）的噪声片段，取最终 **Top N**（默认 `6` 条）注入 Prompt。
5. **优雅降级策略（绝不静默丢数据或阻断问数）**：
   - 若系统未配置 `RERANK` 模型或精排请求超时/失败：自动降级为 RRF 融合排序 Top N，并在检索结果与审计日志 `retrieved_chunks_json` 中显式记录 `rerankDegraded: true` 与原因。
   - 若系统未配置 `EMBEDDING` 模型或向量维度不匹配：自动退回 `BM25` 词法检索并标记 `vectorDegraded: true`。
6. **索引生命周期**：
   - 新增/修改知识条目后自动异步切片并调用默认 `EMBEDDING` 模型生成向量，更新 `index_status`（`PENDING` → `INDEXING` → `READY` / `FAILED`）。
   - 当管理员在「模型管理」中切换默认 `EMBEDDING` 模型时，前端弹出提示条，支持一键触发 `POST /api/askdata/knowledge/reindex-all` 对所有启用知识重建向量切片。

---

## 5. 数据库表结构设计（Flyway `V54__askdata_module.sql`）

> 所有表在 `db/migration/V54__askdata_module.sql`（H2/PG 兼容，使用 `BIGINT GENERATED BY DEFAULT AS IDENTITY`、`TEXT`、`BOOLEAN`）与 `db/mysql/V54__askdata_module.sql`（MySQL 8，使用 `BIGINT AUTO_INCREMENT`、`LONGTEXT`、`TINYINT(1)`）中保持字段与约束完全对等。

### 5.1 `askdata_models`（模型配置表）
| 字段名 | 类型（PG/H2 \| MySQL） | 约束 / 说明 |
| :--- | :--- | :--- |
| `id` | `BIGINT` | 主键自增 |
| `name` | `VARCHAR(128)` | NOT NULL，展示名称 |
| `model_type` | `VARCHAR(24)` | NOT NULL，CHECK (`CHAT`, `EMBEDDING`, `RERANK`) |
| `provider_preset` | `VARCHAR(64)` | NOT NULL，如 `OPENAI`, `DEEPSEEK`, `QWEN`, `OLLAMA`, `VLLM`, `SILICONFLOW`, `XINFERENCE`, `CUSTOM` |
| `base_url` | `VARCHAR(512)` | NOT NULL，API 根地址 |
| `model_name` | `VARCHAR(160)` | NOT NULL，接口模型标识 |
| `api_key_encrypted` | `TEXT` | 加密后的密钥（本地免鉴权服务可为 NULL/空） |
| `embedding_dim` | `INTEGER` | 向量维度（`EMBEDDING` 专用，测试或首次调用后回填） |
| `temperature` | `DOUBLE` / `DOUBLE` | 默认 `0.1`（`CHAT` 专用） |
| `max_tokens` | `INTEGER` | 默认 `4096`（`CHAT` 专用） |
| `timeout_seconds` | `INTEGER` | 默认 `60` |
| `top_n` | `INTEGER` | 默认 `6`（`RERANK` 专用） |
| `score_threshold` | `DOUBLE` | 默认 `0.35`（`RERANK` 专用） |
| `is_default` | `BOOLEAN` | NOT NULL DEFAULT FALSE（同 `model_type` 内至多 1 个默认） |
| `enabled` | `BOOLEAN` | NOT NULL DEFAULT TRUE |
| `last_test_status` | `VARCHAR(24)` | `UNTESTED` / `SUCCESS` / `FAILED` |
| `last_test_latency_ms` | `INTEGER` | 最近一次测试耗时 |
| `last_test_message` | `VARCHAR(500)` | 测试结果摘要 |
| `created_by` | `BIGINT` | FK `users(id)` |
| `created_at` / `updated_at` | `TIMESTAMP` | 创建与更新时间 |

### 5.2 `askdata_knowledge_dirs`（知识目录树表）
| 字段名 | 类型 | 约束 / 说明 |
| :--- | :--- | :--- |
| `id` | `BIGINT` | 主键自增 |
| `parent_id` | `BIGINT` | 自引用 FK `askdata_knowledge_dirs(id)`，根节点为 NULL |
| `name` | `VARCHAR(128)` | NOT NULL |
| `sort_order` | `INTEGER` | NOT NULL DEFAULT 0 |
| `created_by` | `BIGINT` | FK `users(id)` |
| `created_at` / `updated_at` | `TIMESTAMP` | 创建与更新时间 |

### 5.3 `askdata_knowledge_items`（知识条目主表）
| 字段名 | 类型 | 约束 / 说明 |
| :--- | :--- | :--- |
| `id` | `BIGINT` | 主键自增 |
| `dir_id` | `BIGINT` | FK `askdata_knowledge_dirs(id)`，可为空（默认归属未分组/根目录） |
| `item_type` | `VARCHAR(24)` | NOT NULL，CHECK (`TERM`, `SQL_EXAMPLE`, `RULE`, `DOCUMENT`) |
| `title` | `VARCHAR(255)` | NOT NULL（术语名 / 标准问法 / 规则名 / 文档名） |
| `content` | `TEXT` / `LONGTEXT` | NOT NULL（口径说明 / 备注 / 规则正文 / 文档全文） |
| `synonyms_json` | `TEXT` | JSON 数组，术语同义词列表 |
| `sql_text` | `TEXT` / `LONGTEXT` | 标准 SQL 语句（`SQL_EXAMPLE` 专用） |
| `scope_type` | `VARCHAR(24)` | NOT NULL DEFAULT `'GLOBAL'`，CHECK (`GLOBAL`, `BI_DATASET`, `DATA_SOURCE`) |
| `scope_id` | `BIGINT` | 对应的 `bi_datasets.id` 或 `data_sources.id`（`GLOBAL` 时为 NULL） |
| `scope_name` | `VARCHAR(160)` | 冗余作用域展示名 |
| `chunk_size` | `INTEGER` | NOT NULL DEFAULT 500 |
| `chunk_overlap` | `INTEGER` | NOT NULL DEFAULT 80 |
| `chunk_count` | `INTEGER` | NOT NULL DEFAULT 0 |
| `index_status` | `VARCHAR(24)` | NOT NULL DEFAULT `'PENDING'`，CHECK (`PENDING`, `INDEXING`, `READY`, `FAILED`) |
| `index_error` | `VARCHAR(1000)` | 索引失败错误信息 |
| `embedding_model_id` | `BIGINT` | 最近索引使用的模型 ID |
| `indexed_at` | `TIMESTAMP` | 最近成功索引时间 |
| `source_type` | `VARCHAR(24)` | NOT NULL DEFAULT `'MANUAL'`，CHECK (`MANUAL`, `DOC_IMPORT`, `LOG_PROMOTED`) |
| `enabled` | `BOOLEAN` | NOT NULL DEFAULT TRUE |
| `created_by` | `BIGINT` | FK `users(id)` |
| `created_at` / `updated_at` | `TIMESTAMP` | 创建与更新时间 |

### 5.4 `askdata_knowledge_chunks`（知识切片与向量表）
| 字段名 | 类型 | 约束 / 说明 |
| :--- | :--- | :--- |
| `id` | `BIGINT` | 主键自增 |
| `item_id` | `BIGINT` | NOT NULL，FK `askdata_knowledge_items(id) ON DELETE CASCADE` |
| `chunk_index` | `INTEGER` | NOT NULL，切片序号 |
| `chunk_text` | `TEXT` / `LONGTEXT` | NOT NULL，实际切片内容 |
| `token_count` | `INTEGER` | NOT NULL DEFAULT 0 |
| `embedding_model_id` | `BIGINT` | 生成该向量的模型 ID |
| `embedding_dim` | `INTEGER` | 向量维度 |
| `embedding_json` | `TEXT` / `LONGTEXT` | 浮点数组 JSON（未配置向量模型时可为空，支持 BM25 先行可用） |
| `created_at` | `TIMESTAMP` | 创建时间 |

### 5.5 `askdata_sessions`（问数会话表）
| 字段名 | 类型 | 约束 / 说明 |
| :--- | :--- | :--- |
| `id` | `BIGINT` | 主键自增 |
| `title` | `VARCHAR(255)` | NOT NULL |
| `target_type` | `VARCHAR(24)` | NOT NULL，CHECK (`BI_DATASET`, `DATA_SOURCE`) |
| `target_id` | `BIGINT` | NOT NULL，数据集 ID 或数据源 ID |
| `target_tables_json` | `TEXT` | 数据源直连模式勾选的表名数组 JSON |
| `model_id` | `BIGINT` | 可选，当前会话选用的对话模型 ID（NULL 走默认模型） |
| `user_id` | `BIGINT` | NOT NULL，FK `users(id)` |
| `created_at` / `updated_at` | `TIMESTAMP` | 创建与更新时间 |

### 5.6 `askdata_messages`（对话消息与问答审计日志表）
| 字段名 | 类型 | 约束 / 说明 |
| :--- | :--- | :--- |
| `id` | `BIGINT` | 主键自增 |
| `session_id` | `BIGINT` | NOT NULL，FK `askdata_sessions(id) ON DELETE CASCADE` |
| `user_id` | `BIGINT` | NOT NULL，FK `users(id)` |
| `username` | `VARCHAR(64)` | NOT NULL |
| `target_type` | `VARCHAR(24)` | NOT NULL |
| `target_id` | `BIGINT` | NOT NULL |
| `target_name` | `VARCHAR(160)` | NOT NULL，快照名称便于日志检索 |
| `model_name` | `VARCHAR(160)` | 使用的对话模型名称 |
| `question` | `TEXT` / `LONGTEXT` | NOT NULL，用户原始提问 |
| `rewritten_question` | `TEXT` / `LONGTEXT` | 多轮上下文改写后的检索问法 |
| `retrieved_chunks_json` | `TEXT` / `LONGTEXT` | 召回片段及 `bm25Score`/`vectorScore`/`rrfScore`/`rerankScore`/`degraded` 明细 |
| `generated_sql` | `TEXT` / `LONGTEXT` | 初次生成的 SQL |
| `retried_sql` | `TEXT` / `LONGTEXT` | 报错自动纠错后的 SQL（无纠错则为 NULL） |
| `chart_spec_json` | `TEXT` / `LONGTEXT` | 推荐图表类型、维度/指标映射与系列配置 |
| `result_preview_json` | `TEXT` / `LONGTEXT` | 结果集列信息与前 100 行快照 |
| `answer_summary` | `TEXT` / `LONGTEXT` | 流式生成的业务结论摘要 |
| `followup_questions_json` | `TEXT` | 推荐追问列表 JSON |
| `row_count` | `INTEGER` | 返回行数 |
| `rag_ms` / `llm_ms` / `sql_ms` / `total_ms` | `INTEGER` | 各阶段耗时（毫秒） |
| `prompt_tokens` / `completion_tokens` | `INTEGER` | Token 统计 |
| `status` | `VARCHAR(24)` | NOT NULL，CHECK (`SUCCESS`, `SQL_ERROR`, `LLM_ERROR`, `BLOCKED`) |
| `error_message` | `TEXT` | 异常或安全拦截原因 |
| `feedback` | `VARCHAR(16)` | `UP` / `DOWN` / NULL |
| `feedback_note` | `VARCHAR(500)` | 用户点踩补充原因 |
| `feedback_status` | `VARCHAR(24)` | `NONE` / `PENDING` / `PROMOTED` / `IGNORED` |
| `promoted_knowledge_id` | `BIGINT` | 已沉淀的知识库条目 ID |
| `created_at` | `TIMESTAMP` | 创建时间 |

索引设计：`idx_askdata_models_type_default`、`idx_askdata_kb_dir_type`、`idx_askdata_chunks_item`、`idx_askdata_sessions_user`、`idx_askdata_messages_session`、`idx_askdata_messages_created_status`。

---

## 6. 核心 REST 与 SSE API 契约（`/api/askdata/**`）

### 6.1 智能问数对话接口
| 方法与路径 | 权限码 | 说明与关键入出参 |
| :--- | :--- | :--- |
| `GET /api/askdata/targets` | `askdata.chat.use` | 返回当前用户可见的 BI 数据集列表及数据源清单；支持 `GET /api/askdata/targets/sources/{id}/tables` 探测直连表列表 |
| `GET/POST /api/askdata/sessions` | `askdata.chat.use` | 查询当前用户的会话列表（支持 `keyword` 搜索）/ 创建新会话 |
| `PUT/DELETE /api/askdata/sessions/{id}` | `askdata.chat.use` | 重命名或切换上下文 / 删除个人会话 |
| `GET /api/askdata/sessions/{id}/messages` | `askdata.chat.use` | 获取会话内历史消息列表 |
| `POST /api/askdata/chat/stream` | `askdata.chat.use` | **SSE 流式问答接口**：请求体含 `sessionId`, `question`, `targetType`, `targetId`, `tables`, `modelId`；依次推送事件：<br>1. `event: stage`（`rewriting` → `retrieving` → `generating` → `executing` → `retrying` → `summarizing`）<br>2. `event: retrieval`（召回知识与各路打分）<br>3. `event: sql`（只读 SQL 与安全提示）<br>4. `event: result`（列结构、数据行与 `chartSpec`）<br>5. `event: delta`（逐块结论文本）<br>6. `event: done`（落库后的完整 `messageId`、追问建议与耗时统计） |
| `POST /api/askdata/messages/{id}/feedback` | `askdata.chat.use` | 提交 `UP`/`DOWN` 与备注；`DOWN` 自动置 `feedback_status = PENDING` |
| `GET /api/askdata/messages/{id}/export` | `askdata.chat.export` | 基于已验证只读 SQL 导出完整 Excel/CSV（复用 `BiExcelExporter` 风格流式下载） |

### 6.2 知识库与企业级 RAG 调试接口
| 方法与路径 | 权限码 | 说明与关键入出参 |
| :--- | :--- | :--- |
| `GET/POST/PUT/DELETE /api/askdata/knowledge/dirs` | `askdata.knowledge.*` | 知识目录树 CRUD 与拖拽排序（完全适配 `DirectoryTree.vue` 接口协议） |
| `GET /api/askdata/knowledge` | `askdata.knowledge.read` | 分页查询，参数：`dirId`, `itemType`, `scopeType`, `indexStatus`, `enabled`, `keyword`, `page`, `size` |
| `POST /api/askdata/knowledge` / `PUT /{id}` | `askdata.knowledge.create` / `update` | 新增或编辑知识条目，保存后自动触发切片与向量索引 |
| `POST /api/askdata/knowledge/import-doc` | `askdata.knowledge.import` | 上传 `.md` / `.txt` 文档并按配置切片入库 |
| `DELETE /api/askdata/knowledge/{id}` & `POST /batch-delete` | `askdata.knowledge.delete` | 单个或批量删除（级联删除切片并同步清理 `VectorIndexStore`） |
| `POST /api/askdata/knowledge/{id}/reindex` & `/reindex-all` | `askdata.knowledge.update` | 重建单条或全量向量索引 |
| `POST /api/askdata/knowledge/test-sql` | `askdata.knowledge.read` | 对「标准问答 SQL」执行只读安全校验并试跑预览前 20 行 |
| `POST /api/askdata/knowledge/retrieval-debug` | `askdata.knowledge.read` | **召回调试接口**：输入 `query`、`scopeType`、`scopeId`、`topN`，返回作用域过滤后每条切片的 `bm25Score`、`vectorScore`、`rrfScore`、`rerankScore`、`kept`（是否入选）与降级标记 |

### 6.3 模型管理接口
| 方法与路径 | 权限码 | 说明与关键入出参 |
| :--- | :--- | :--- |
| `GET /api/askdata/models` | `askdata.model.read` | 分页/列表查询，支持按 `modelType`、`enabled`、`keyword` 过滤；密钥字段返回脱敏掩码 |
| `POST /api/askdata/models` / `PUT /{id}` | `askdata.model.create` / `update` | 新增或编辑模型（支持 `CHAT`/`EMBEDDING`/`RERANK`；更新时 `apiKey` 为空不覆盖原密钥） |
| `POST /api/askdata/models/{id}/default` | `askdata.model.update` | 设为当前类型的默认模型（若切换默认 `EMBEDDING` 返回 `reindexRecommended: true` 提示重建索引） |
| `POST /api/askdata/models/{id}/test` & `/test-draft` | `askdata.model.test` | 连通性测试：Chat 发起短探针、Embedding 校验并回写 `embeddingDim`、Rerank 校验样例排序分数，返回延迟毫秒数 |
| `DELETE /api/askdata/models/{id}` | `askdata.model.delete` | 删除模型配置（禁止直接删除正在被大量会话/索引强依赖前提示确认） |

### 6.4 问答日志与反馈闭环接口
| 方法与路径 | 权限码 | 说明与关键入出参 |
| :--- | :--- | :--- |
| `GET /api/askdata/logs/stats` | `askdata.log.read` | 返回今日问答总次数、SQL 执行成功率、平均端到端耗时及各阶段平均耗时、待处理点踩数 |
| `GET /api/askdata/logs` | `askdata.log.read` | 分页审计查询，支持 `keyword`、`status`、`feedback`、`feedbackStatus`、`startTime`、`endTime` |
| `POST /api/askdata/logs/{id}/promote` | `askdata.log.promote` | 一键沉淀为知识库 `SQL_EXAMPLE`（允许提交修正后的标准问法、SQL 与作用域），自动把原日志置为 `PROMOTED` 并触发向量索引 |
| `PUT /api/askdata/logs/{id}/feedback-status` | `askdata.log.feedback` | 将点踩日志标记为 `IGNORED` 或已处理 |
| `DELETE /api/askdata/logs` | `askdata.log.delete` | 单条或批量删除日志 |

---

## 7. 前端界面与交互规范

1. **目录与布局规范（严格对齐 [AGENTS.md](file:///d:/ai-agent/data-process/AGENTS.md)）**：
   - 「知识库」左侧知识目录树直接复用现有 [DirectoryTree.vue](file:///d:/ai-agent/data-process/frontend/src/DirectoryTree.vue) 与 [directory-panel.css](file:///d:/ai-agent/data-process/frontend/src/directory-panel.css)，与数据资产、数据处理保持 100% 一致的 `.catalog-panel`、`36px` 行高、`#438fd6` 3px 左侧选中条、灰色文件夹 SVG 与悬停 `⋯` 右键操作菜单。
   - 「智能问数」左侧历史会话面板同步采用 `.catalog-panel` + `.catalog-header` + `.catalog-search` 统一样式，内部 `min-height: 0` 纵向滚动。
   - 所有列表页面（知识库 / 模型管理 / 问答日志）均采用全高工作区：上方工具栏严格分为左右两区（左侧放输入框/下拉筛选/「查询」按钮并支持回车查询；右侧放「召回测试」「重建向量索引」「批量删除」「新增」「刷新」等操作按钮，新增主按钮统一用「新增」文案），表格填满中间剩余空间，分页作为底部页脚与工作区下沿对齐。
2. **确认交互规范**：
   - 所有删除、批量删除、模型停用及模型删除均统一使用 `ElMessageBox.confirm`（`type: 'warning'`），禁止使用气泡确认框；取消、关闭或按 `Escape` 绝不执行操作。
3. **可视化与流式体验**：
   - 「智能问数」使用 `fetch` + `ReadableStream` 读取 SSE 流，实时更新步骤进度条、SQL 代码块、ECharts 图表（支持用户切换折线/柱状/饼图/明细表）与打字机式总结文本，提供「停止生成」中断 `AbortController`。
   - 「知识库」提供右侧滑出式 **「企业级召回测试」抽屉**，直观展示 `BM25 词法分`、`Embedding 向量分`、`RRF 融合分`、`Rerank 精排分` 与最终 Prompt 入选状态。

---

## 8. NL2SQL 安全防线、错误处理与测试验收

### 8.1 安全护栏
1. **只读 SQL 强制校验**：`AskDataSqlValidator` 解析 SQL AST，**仅允许单条 `SELECT` 或 `WITH ... SELECT`**；严禁多语句分号拼接，拦截一切 `INSERT / UPDATE / DELETE / MERGE / DROP / ALTER / TRUNCATE / CREATE / GRANT / CALL / EXEC`，拦截越权写操作直接记入日志 `status = BLOCKED`。
2. **自动限流与超时**：若生成的 SQL 未包含 `LIMIT` / `FETCH FIRST` / `ROWNUM`，由方言包装器自动套壳限制最大返回 **1000 行**（导出受单独最大上限保护）；JDBC 查询超时默认 **30 秒**。
3. **权限穿透**：执行前二次校验当前用户对该 `BI_DATASET` 或 `DATA_SOURCE` 的读取权限，防止通过直接构造 `targetId` 越权查数。
4. **失败自动纠错**：若 SQL 执行时报语法或字段不存在错误，自动把报错信息连同原 Schema 发给大模型重新修正 1 次（记录至 `retried_sql`），仍失败则返回友好报错提示。

### 8.2 验证与测试计划
- **后端单元测试**：
  - `AskDataSqlValidatorTest`：验证合法 `SELECT`/`WITH` 放行，拦截 DML/DDL/注释注入/多语句分号/未知语法。
  - `AskDataRagPipelineTest`：验证作用域隔离过滤、BM25+Vector RRF 融合排序、Rerank 分数阈值截断、以及 Rerank/Embedding 故障时的优雅降级标记。
  - `DocumentChunkerTest`：验证 Markdown/长文本按 `chunkSize`/`overlap` 切片正确性与边界条件。
  - `AskDataModelClientTest` & `AskDataChatOrchestratorTest`：基于 Mock HTTP Server 模拟 OpenAI Chat（含流式 SSE）、Embedding、Rerank 响应，验证密钥 `CredentialCipher` 加密与前端脱敏、报错自动重试 1 次及日志落库。
  - Flyway 迁移校验：在 H2（及兼容校验 MySQL 脚本）中验证 `V54__askdata_module.sql` 幂等建表、5 个菜单与 16 个权限码写入。
- **前端构建与规范验收**：
  - `npm run build` 零错误通过；
  - 验证菜单与 16 个 `canPermission(...)` 权限显隐控制；
  - 验证四个页面工具栏左右分区、回车查询、`DirectoryTree` 目录样式复用、全高底部页脚分页与 `ElMessageBox.confirm` 警告弹框行为。
