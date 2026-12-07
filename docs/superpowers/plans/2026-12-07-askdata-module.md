# 「智能问数」模块实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在 DataSphere 数据治理平台中落地一级菜单「智能问数」及 4 个核心闭环二级菜单（智能问数 / 知识库 / 模型管理 / 问答日志），打通 BI 数据集 + 数据源双轨问数、OpenAI 兼容三类模型（Chat / Embedding / Rerank）以及企业级多路混合检索 RAG 管道。

**Architecture:** 后端在 `com.example.governance.askdata` 下按 `model`、`knowledge`、`rag`、`engine`、`chat`、`log` 六个高内聚子包独立组织，复用 `CredentialCipher`、`BiDatasetStore`、`BiQueryEngine`、`BiSqlGuard`、`DataSourceStore`、`DatabaseInspector`、`ExecutionDataSourceProvider` 与 `AuditLog`；前端在 `frontend/src/askdata/` 下实现 4 个视图及统一 SSE/图表组件，左侧知识目录直接复用 `DirectoryTree.vue` 与 `directory-panel.css`。

**Tech Stack:** Java 21 / Spring Boot 3 / JdbcTemplate / Flyway (H2 & MySQL 8) / JSqlParser 4.9 / Apache POI / Vue 3.5 / Element Plus 2.14 / ECharts 6

---

## File Structure

### 后端新增与修改文件
- Create: `backend/src/main/resources/db/migration/V54__askdata_module.sql` — H2/PG 建表、索引、16 条权限码、5 条菜单及管理员默认授权
- Create: `backend/src/main/resources/db/mysql/V54__askdata_module.sql` — MySQL 8 对等迁移脚本
- Modify: `backend/src/main/java/com/example/governance/security/PermissionCatalog.java` — 注册 16 个 `askdata.*` 权限项及 `/api/askdata/**` 路由授权映射
- Create: `backend/src/main/java/com/example/governance/askdata/AskDataConfiguration.java` — 装配所有 `askdata` Bean
- Create: `backend/src/main/java/com/example/governance/askdata/model/AskDataModelModels.java` — 模型 DTO / Record 定义
- Create: `backend/src/main/java/com/example/governance/askdata/model/AskDataModelStore.java` — 模型存储、默认模型唯一性维护及 API Key 加密脱敏
- Create: `backend/src/main/java/com/example/governance/askdata/model/AskDataModelClient.java` — OpenAI 兼容 Chat（同步/SSE流式）、Embedding、Rerank HTTP 客户端
- Create: `backend/src/main/java/com/example/governance/askdata/model/AskDataModelController.java` — `/api/askdata/models/**` 控制器
- Create: `backend/src/main/java/com/example/governance/askdata/knowledge/AskDataKnowledgeModels.java` — 目录、条目、切片、召回调试 DTO
- Create: `backend/src/main/java/com/example/governance/askdata/knowledge/AskDataKnowledgeDirStore.java` — 知识目录树 CRUD、防环、排序及删除引用保护
- Create: `backend/src/main/java/com/example/governance/askdata/knowledge/DocumentChunker.java` — Markdown/纯文本按标题与段落重叠切片器
- Create: `backend/src/main/java/com/example/governance/askdata/knowledge/AskDataKnowledgeStore.java` — 四类知识条目、切片与索引状态持久化
- Create: `backend/src/main/java/com/example/governance/askdata/rag/VectorIndexStore.java` — 向量索引接口抽象
- Create: `backend/src/main/java/com/example/governance/askdata/rag/InMemoryVectorIndexStore.java` — 内置分片余弦向量索引（懒加载 + 增量同步）
- Create: `backend/src/main/java/com/example/governance/askdata/rag/SparseBm25Retriever.java` — 中文词元/二元分词 + 同义词 BM25 词法打分器
- Create: `backend/src/main/java/com/example/governance/askdata/rag/AskDataRagPipeline.java` — 作用域预过滤 → Dense + BM25 → RRF 融合 → Rerank 精排 + 降级标记
- Create: `backend/src/main/java/com/example/governance/askdata/knowledge/AskDataKnowledgeController.java` — 知识库目录、条目、文档导入、重索引、SQL 试跑、召回调试接口
- Create: `backend/src/main/java/com/example/governance/askdata/engine/AskDataSqlValidator.java` — 基于 JSqlParser 的单条只读 SQL 强校验与 `LIMIT 1000` 自动包装
- Create: `backend/src/main/java/com/example/governance/askdata/engine/AskDataSchemaResolver.java` — 双轨（BI数据集 / 数据源直连）Schema 上下文解析器
- Create: `backend/src/main/java/com/example/governance/askdata/engine/AskDataQueryExecutor.java` — BI 数据集与数据源直连受控只读执行器（30s 超时）
- Create: `backend/src/main/java/com/example/governance/askdata/engine/ChartRecommender.java` — 结果集结构识别与 ECharts 图表自动推荐器
- Create: `backend/src/main/java/com/example/governance/askdata/chat/AskDataSessionStore.java` — 会话与消息历史存储
- Create: `backend/src/main/java/com/example/governance/askdata/chat/AskDataChatOrchestrator.java` — 意图改写、RAG、NL2SQL、纠错重试 1 次、流式总结与落库编排
- Create: `backend/src/main/java/com/example/governance/askdata/chat/AskDataChatController.java` — `/targets`、`/sessions`、`/chat/stream` (SSE)、`/messages/{id}/feedback`、`/messages/{id}/export`
- Create: `backend/src/main/java/com/example/governance/askdata/log/AskDataLogStore.java` — 审计日志筛选、统计指标及沉淀知识库状态流转
- Create: `backend/src/main/java/com/example/governance/askdata/log/AskDataLogController.java` — `/logs/stats`、`/logs`、`/logs/{id}/promote`、`/logs/{id}/feedback-status`、批量删除

### 前端新增与修改文件
- Modify: `frontend/src/menu-icons.js` — 新增 `askdata`、`askdataChat`、`askdataKnowledge`、`askdataModel`、`askdataLog` 图标及标签
- Modify: `frontend/src/App.vue` — 引入智能问数视图并接入 `section === 'askdata'` 路由
- Create: `frontend/src/askdata/askdata-api.js` — REST 请求封装（复用 `authorizedRequest`）与 `fetch` ReadableStream SSE 解析器
- Create: `frontend/src/askdata/AskDataChartRenderer.vue` — 基于 ECharts 6 渲染指标卡 / 折线 / 柱状 / 饼图 / 明细表切换
- Create: `frontend/src/askdata/AskDataModels.vue` — 模型管理页面（三类模型、预设回填、保存前测试、默认切换提示、确认弹窗）
- Create: `frontend/src/askdata/AskDataLogs.vue` — 问答日志与监控页面（4 指标卡、详情抽屉、一键沉淀知识库弹窗、确认弹窗）
- Create: `frontend/src/askdata/AskDataKnowledge.vue` — 知识库页面（复用 `DirectoryTree.vue`、4 个知识 Tab、索引状态、SQL 试跑、企业级召回测试抽屉）
- Create: `frontend/src/askdata/AskDataChat.vue` — 智能问数对话分析工作台（历史会话目录、双轨数据源选择、SSE 思考/RAG/SQL/图表/总结渲染）

---

### Task 1: Flyway 双库迁移（V54）与 RBAC 路由权限注册

**Files:**
- Create: `backend/src/main/resources/db/migration/V54__askdata_module.sql`
- Create: `backend/src/main/resources/db/mysql/V54__askdata_module.sql`
- Modify: `backend/src/main/java/com/example/governance/security/PermissionCatalog.java:165-181,183-196,400-415`
- Test: `backend/src/test/java/com/example/governance/askdata/AskDataMigrationAndPermissionTest.java`

- [ ] **Step 1: Write the failing test**

```java
package com.example.governance.askdata;

import com.example.governance.security.PermissionCatalog;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AskDataMigrationAndPermissionTest {
    @Test
    void registersSixteenAskDataPermissionsAndRoutes() {
        var codes = PermissionCatalog.all().stream()
                .map(PermissionCatalog.Entry::permissionCode)
                .filter(c -> c.startsWith("askdata."))
                .toList();
        assertEquals(16, codes.size());
        assertEquals("askdata.chat.use", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/askdata/chat/stream"));
        assertEquals("askdata.knowledge.read", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/askdata/knowledge/retrieval-debug"));
        assertEquals("askdata.model.test", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/askdata/models/1/test"));
        assertEquals("askdata.log.promote", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/askdata/logs/1/promote"));
    }

    @Test
    void migratesAskDataTablesMenusAndPermissionsInH2() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        assertEquals(5, jdbc.queryForObject("SELECT COUNT(*) FROM menus WHERE component='askdata' OR component LIKE 'askdata/%'", Integer.class));
        assertEquals(16, jdbc.queryForObject("SELECT COUNT(*) FROM permission_catalog WHERE module_code LIKE 'askdata.%'", Integer.class));
        assertDoesNotThrow(() -> jdbc.queryForObject("SELECT COUNT(*) FROM askdata_models", Integer.class));
        assertDoesNotThrow(() -> jdbc.queryForObject("SELECT COUNT(*) FROM askdata_knowledge_chunks", Integer.class));
        assertDoesNotThrow(() -> jdbc.queryForObject("SELECT COUNT(*) FROM askdata_messages", Integer.class));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn -f backend/pom.xml test -Dtest=AskDataMigrationAndPermissionTest`
Expected: FAIL with missing `askdata.*` permissions and missing V54 migration tables.

- [ ] **Step 3: Create H2/PG migration script `V54__askdata_module.sql`**

Write `backend/src/main/resources/db/migration/V54__askdata_module.sql`:
```sql
CREATE TABLE askdata_models (
    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    name VARCHAR(128) NOT NULL,
    model_type VARCHAR(24) NOT NULL,
    provider_preset VARCHAR(64) NOT NULL,
    base_url VARCHAR(512) NOT NULL,
    model_name VARCHAR(160) NOT NULL,
    api_key_encrypted TEXT,
    embedding_dim INTEGER,
    temperature DOUBLE PRECISION NOT NULL DEFAULT 0.1,
    max_tokens INTEGER NOT NULL DEFAULT 4096,
    timeout_seconds INTEGER NOT NULL DEFAULT 60,
    top_n INTEGER NOT NULL DEFAULT 6,
    score_threshold DOUBLE PRECISION NOT NULL DEFAULT 0.35,
    is_default BOOLEAN NOT NULL DEFAULT FALSE,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    last_test_status VARCHAR(24) NOT NULL DEFAULT 'UNTESTED',
    last_test_latency_ms INTEGER,
    last_test_message VARCHAR(500),
    created_by BIGINT REFERENCES users(id),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_askdata_model_type CHECK (model_type IN ('CHAT', 'EMBEDDING', 'RERANK'))
);
CREATE INDEX idx_askdata_models_type_default ON askdata_models(model_type, is_default, enabled);

CREATE TABLE askdata_knowledge_dirs (
    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    parent_id BIGINT REFERENCES askdata_knowledge_dirs(id),
    name VARCHAR(128) NOT NULL,
    sort_order INTEGER NOT NULL DEFAULT 0,
    created_by BIGINT REFERENCES users(id),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_askdata_kb_dirs_parent ON askdata_knowledge_dirs(parent_id, sort_order);

CREATE TABLE askdata_knowledge_items (
    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    dir_id BIGINT REFERENCES askdata_knowledge_dirs(id),
    item_type VARCHAR(24) NOT NULL,
    title VARCHAR(255) NOT NULL,
    content TEXT NOT NULL,
    synonyms_json TEXT NOT NULL DEFAULT '[]',
    sql_text TEXT,
    scope_type VARCHAR(24) NOT NULL DEFAULT 'GLOBAL',
    scope_id BIGINT,
    scope_name VARCHAR(160) NOT NULL DEFAULT '全局通用',
    chunk_size INTEGER NOT NULL DEFAULT 500,
    chunk_overlap INTEGER NOT NULL DEFAULT 80,
    chunk_count INTEGER NOT NULL DEFAULT 0,
    index_status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
    index_error VARCHAR(1000),
    embedding_model_id BIGINT,
    indexed_at TIMESTAMP,
    source_type VARCHAR(24) NOT NULL DEFAULT 'MANUAL',
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_by BIGINT REFERENCES users(id),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_askdata_kb_item_type CHECK (item_type IN ('TERM', 'SQL_EXAMPLE', 'RULE', 'DOCUMENT')),
    CONSTRAINT chk_askdata_kb_scope_type CHECK (scope_type IN ('GLOBAL', 'BI_DATASET', 'DATA_SOURCE')),
    CONSTRAINT chk_askdata_kb_index_status CHECK (index_status IN ('PENDING', 'INDEXING', 'READY', 'FAILED')),
    CONSTRAINT chk_askdata_kb_source_type CHECK (source_type IN ('MANUAL', 'DOC_IMPORT', 'LOG_PROMOTED'))
);
CREATE INDEX idx_askdata_kb_dir_type ON askdata_knowledge_items(dir_id, item_type, enabled);

CREATE TABLE askdata_knowledge_chunks (
    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    item_id BIGINT NOT NULL REFERENCES askdata_knowledge_items(id) ON DELETE CASCADE,
    chunk_index INTEGER NOT NULL,
    chunk_text TEXT NOT NULL,
    token_count INTEGER NOT NULL DEFAULT 0,
    embedding_model_id BIGINT,
    embedding_dim INTEGER,
    embedding_json TEXT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_askdata_chunks_item ON askdata_knowledge_chunks(item_id, chunk_index);

CREATE TABLE askdata_sessions (
    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    title VARCHAR(255) NOT NULL,
    target_type VARCHAR(24) NOT NULL,
    target_id BIGINT NOT NULL,
    target_tables_json TEXT NOT NULL DEFAULT '[]',
    model_id BIGINT,
    user_id BIGINT NOT NULL REFERENCES users(id),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_askdata_session_target CHECK (target_type IN ('BI_DATASET', 'DATA_SOURCE'))
);
CREATE INDEX idx_askdata_sessions_user ON askdata_sessions(user_id, updated_at);

CREATE TABLE askdata_messages (
    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    session_id BIGINT NOT NULL REFERENCES askdata_sessions(id) ON DELETE CASCADE,
    user_id BIGINT NOT NULL REFERENCES users(id),
    username VARCHAR(64) NOT NULL,
    target_type VARCHAR(24) NOT NULL,
    target_id BIGINT NOT NULL,
    target_name VARCHAR(160) NOT NULL,
    model_name VARCHAR(160) NOT NULL DEFAULT '',
    question TEXT NOT NULL,
    rewritten_question TEXT,
    retrieved_chunks_json TEXT,
    generated_sql TEXT,
    retried_sql TEXT,
    chart_spec_json TEXT,
    result_preview_json TEXT,
    answer_summary TEXT,
    followup_questions_json TEXT,
    row_count INTEGER NOT NULL DEFAULT 0,
    rag_ms INTEGER NOT NULL DEFAULT 0,
    llm_ms INTEGER NOT NULL DEFAULT 0,
    sql_ms INTEGER NOT NULL DEFAULT 0,
    total_ms INTEGER NOT NULL DEFAULT 0,
    prompt_tokens INTEGER NOT NULL DEFAULT 0,
    completion_tokens INTEGER NOT NULL DEFAULT 0,
    status VARCHAR(24) NOT NULL,
    error_message TEXT,
    feedback VARCHAR(16),
    feedback_note VARCHAR(500),
    feedback_status VARCHAR(24) NOT NULL DEFAULT 'NONE',
    promoted_knowledge_id BIGINT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_askdata_msg_status CHECK (status IN ('SUCCESS', 'SQL_ERROR', 'LLM_ERROR', 'BLOCKED')),
    CONSTRAINT chk_askdata_msg_fb_status CHECK (feedback_status IN ('NONE', 'PENDING', 'PROMOTED', 'IGNORED'))
);
CREATE INDEX idx_askdata_messages_session ON askdata_messages(session_id, created_at);
CREATE INDEX idx_askdata_messages_created_status ON askdata_messages(created_at, status, feedback_status);

INSERT INTO permission_catalog(permission_code,module_code,module_name,action_code,action_name,description,sort_order) VALUES
('askdata.chat.use','askdata.chat','智能问数','use','使用','发起自然语言提问、多轮追问与会话管理',701),
('askdata.chat.export','askdata.chat','智能问数','export','导出','导出问数结果Excel或CSV',702),
('askdata.knowledge.read','askdata.knowledge','问数知识库','read','查看','查看知识目录、条目及执行召回调试',703),
('askdata.knowledge.create','askdata.knowledge','问数知识库','create','新增','新增知识目录与知识条目',704),
('askdata.knowledge.update','askdata.knowledge','问数知识库','update','修改','修改知识目录、条目、启停与重建向量索引',705),
('askdata.knowledge.delete','askdata.knowledge','问数知识库','delete','删除','删除知识目录与条目（含批量删除）',706),
('askdata.knowledge.import','askdata.knowledge','问数知识库','import','导入','导入参考文档并触发自动切片索引',707),
('askdata.model.read','askdata.model','问数模型管理','read','查看','查看模型配置与连通测试状态',708),
('askdata.model.create','askdata.model','问数模型管理','create','新增','新增模型配置',709),
('askdata.model.update','askdata.model','问数模型管理','update','修改','修改模型、启停与切换默认模型',710),
('askdata.model.delete','askdata.model','问数模型管理','delete','删除','删除模型配置',711),
('askdata.model.test','askdata.model','问数模型管理','test','测试连接','执行模型连通性测试',712),
('askdata.log.read','askdata.log','问答日志','read','查看','查看全员问答审计日志与统计指标',713),
('askdata.log.feedback','askdata.log','问答日志','feedback','处理反馈','标记处理点踩反馈',714),
('askdata.log.promote','askdata.log','问答日志','promote','沉淀知识','将问答日志一键沉淀为知识库标准SQL样例',715),
('askdata.log.delete','askdata.log','问答日志','delete','删除','删除或批量清理问答日志',716);

INSERT INTO role_permissions(role_id,permission)
SELECT 1,pc.permission_code
FROM permission_catalog pc
WHERE pc.module_code LIKE 'askdata.%'
  AND EXISTS (SELECT 1 FROM roles WHERE id=1)
  AND NOT EXISTS (SELECT 1 FROM role_permissions rp WHERE rp.role_id=1 AND rp.permission=pc.permission_code);

INSERT INTO menus(id,parent_id,name,menu_type,route_path,component,permission,icon,sort_order,visible,enabled)
SELECT next_id,NULL,'智能问数','D','/askdata','askdata','','askdata',58,TRUE,TRUE
FROM (SELECT COALESCE(MAX(id),0)+1 AS next_id FROM menus) menu_ids
WHERE NOT EXISTS (SELECT 1 FROM menus WHERE component='askdata' AND parent_id IS NULL);

INSERT INTO menus(id,parent_id,name,menu_type,route_path,component,permission,icon,sort_order,visible,enabled)
SELECT next_id,parent_menu.pid,'智能问数','M','/askdata/chat','askdata/chat','','askdataChat',10,TRUE,TRUE
FROM (SELECT COALESCE(MAX(id),0)+1 AS next_id FROM menus) menu_ids
JOIN (SELECT MIN(id) AS pid FROM menus WHERE component='askdata' AND parent_id IS NULL) parent_menu ON parent_menu.pid IS NOT NULL
WHERE NOT EXISTS (SELECT 1 FROM menus WHERE component='askdata/chat');

INSERT INTO menus(id,parent_id,name,menu_type,route_path,component,permission,icon,sort_order,visible,enabled)
SELECT next_id,parent_menu.pid,'知识库','M','/askdata/knowledge','askdata/knowledge','','askdataKnowledge',20,TRUE,TRUE
FROM (SELECT COALESCE(MAX(id),0)+1 AS next_id FROM menus) menu_ids
JOIN (SELECT MIN(id) AS pid FROM menus WHERE component='askdata' AND parent_id IS NULL) parent_menu ON parent_menu.pid IS NOT NULL
WHERE NOT EXISTS (SELECT 1 FROM menus WHERE component='askdata/knowledge');

INSERT INTO menus(id,parent_id,name,menu_type,route_path,component,permission,icon,sort_order,visible,enabled)
SELECT next_id,parent_menu.pid,'模型管理','M','/askdata/models','askdata/models','','askdataModel',30,TRUE,TRUE
FROM (SELECT COALESCE(MAX(id),0)+1 AS next_id FROM menus) menu_ids
JOIN (SELECT MIN(id) AS pid FROM menus WHERE component='askdata' AND parent_id IS NULL) parent_menu ON parent_menu.pid IS NOT NULL
WHERE NOT EXISTS (SELECT 1 FROM menus WHERE component='askdata/models');

INSERT INTO menus(id,parent_id,name,menu_type,route_path,component,permission,icon,sort_order,visible,enabled)
SELECT next_id,parent_menu.pid,'问答日志','M','/askdata/logs','askdata/logs','','askdataLog',40,TRUE,TRUE
FROM (SELECT COALESCE(MAX(id),0)+1 AS next_id FROM menus) menu_ids
JOIN (SELECT MIN(id) AS pid FROM menus WHERE component='askdata' AND parent_id IS NULL) parent_menu ON parent_menu.pid IS NOT NULL
WHERE NOT EXISTS (SELECT 1 FROM menus WHERE component='askdata/logs');

INSERT INTO role_menus(role_id,menu_id)
SELECT r.id,m.id
FROM roles r
JOIN menus m ON m.component IN ('askdata','askdata/chat','askdata/knowledge','askdata/models','askdata/logs')
WHERE r.id=1
  AND NOT EXISTS (SELECT 1 FROM role_menus rm WHERE rm.role_id=r.id AND rm.menu_id=m.id);
```

- [ ] **Step 4: Create MySQL 8 migration script `db/mysql/V54__askdata_module.sql`**

Write `backend/src/main/resources/db/mysql/V54__askdata_module.sql` with MySQL 8 DDL equivalents (`BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY`, `LONGTEXT`, `DOUBLE`, `TINYINT(1)`, explicit `CONSTRAINT ... FOREIGN KEY`, `INSERT INTO menus ... SELECT ...` identical idempotent inserts).

- [ ] **Step 5: Register permissions and routes in `PermissionCatalog.java`**

In `PermissionCatalog.java`:
1. In `buildEntries()`, append 16 `add(values, ...)` entries for `askdata.chat`, `askdata.knowledge`, `askdata.model`, `askdata.log` matching the Chinese action labels (`使用`, `导出`, `查看`, `新增`, `修改`, `删除`, `导入`, `测试连接`, `处理反馈`, `沉淀知识`).
2. In `add(...)` switch, add:
   - `case "使用" -> "use";`
   - `case "处理反馈" -> "feedback";`
   - `case "沉淀知识" -> "promote";`
3. In `buildRoutes()`, add all `/api/askdata/**` routes (exact paths before wildcards):
```java
        route(routes, "GET", "/api/askdata/targets/sources/*/tables", "askdata.chat.use");
        route(routes, "GET", "/api/askdata/targets", "askdata.chat.use");
        route(routes, "GET", "/api/askdata/sessions/*/messages", "askdata.chat.use");
        route(routes, "GET", "/api/askdata/sessions", "askdata.chat.use");
        route(routes, "POST", "/api/askdata/sessions", "askdata.chat.use");
        route(routes, "PUT", "/api/askdata/sessions/*", "askdata.chat.use");
        route(routes, "DELETE", "/api/askdata/sessions/*", "askdata.chat.use");
        route(routes, "POST", "/api/askdata/chat/stream", "askdata.chat.use");
        route(routes, "POST", "/api/askdata/messages/*/feedback", "askdata.chat.use");
        route(routes, "GET", "/api/askdata/messages/*/export", "askdata.chat.export");

        route(routes, "GET", "/api/askdata/knowledge/dirs", "askdata.knowledge.read");
        route(routes, "POST", "/api/askdata/knowledge/dirs/sort", "askdata.knowledge.update");
        route(routes, "POST", "/api/askdata/knowledge/dirs", "askdata.knowledge.create");
        route(routes, "PUT", "/api/askdata/knowledge/dirs/*", "askdata.knowledge.update");
        route(routes, "DELETE", "/api/askdata/knowledge/dirs/*", "askdata.knowledge.delete");
        route(routes, "POST", "/api/askdata/knowledge/import-doc", "askdata.knowledge.import");
        route(routes, "POST", "/api/askdata/knowledge/batch-delete", "askdata.knowledge.delete");
        route(routes, "POST", "/api/askdata/knowledge/reindex-all", "askdata.knowledge.update");
        route(routes, "POST", "/api/askdata/knowledge/test-sql", "askdata.knowledge.read");
        route(routes, "POST", "/api/askdata/knowledge/retrieval-debug", "askdata.knowledge.read");
        route(routes, "POST", "/api/askdata/knowledge/*/reindex", "askdata.knowledge.update");
        route(routes, "GET", "/api/askdata/knowledge", "askdata.knowledge.read");
        route(routes, "POST", "/api/askdata/knowledge", "askdata.knowledge.create");
        route(routes, "PUT", "/api/askdata/knowledge/*", "askdata.knowledge.update");
        route(routes, "DELETE", "/api/askdata/knowledge/*", "askdata.knowledge.delete");

        route(routes, "POST", "/api/askdata/models/test-draft", "askdata.model.test");
        route(routes, "POST", "/api/askdata/models/*/test", "askdata.model.test");
        route(routes, "POST", "/api/askdata/models/*/default", "askdata.model.update");
        route(routes, "GET", "/api/askdata/models", "askdata.model.read");
        route(routes, "POST", "/api/askdata/models", "askdata.model.create");
        route(routes, "PUT", "/api/askdata/models/*", "askdata.model.update");
        route(routes, "DELETE", "/api/askdata/models/*", "askdata.model.delete");

        route(routes, "GET", "/api/askdata/logs/stats", "askdata.log.read");
        route(routes, "POST", "/api/askdata/logs/*/promote", "askdata.log.promote");
        route(routes, "PUT", "/api/askdata/logs/*/feedback-status", "askdata.log.feedback");
        route(routes, "GET", "/api/askdata/logs", "askdata.log.read");
        route(routes, "POST", "/api/askdata/logs/batch-delete", "askdata.log.delete");
        route(routes, "DELETE", "/api/askdata/logs/*", "askdata.log.delete");
```

- [ ] **Step 6: Run test to verify it passes**

Run: `mvn -f backend/pom.xml test -Dtest=AskDataMigrationAndPermissionTest`
Expected: PASS (2 tests passed).

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/resources/db/migration/V54__askdata_module.sql backend/src/main/resources/db/mysql/V54__askdata_module.sql backend/src/main/java/com/example/governance/security/PermissionCatalog.java backend/src/test/java/com/example/governance/askdata/AskDataMigrationAndPermissionTest.java
git commit -m "feat(askdata): add V54 schema migration and RBAC permissions"
```

---

### Task 2: 模型管理后端与 OpenAI / Embedding / Rerank 客户端

**Files:**
- Create: `backend/src/main/java/com/example/governance/askdata/model/AskDataModelModels.java`
- Create: `backend/src/main/java/com/example/governance/askdata/model/AskDataModelStore.java`
- Create: `backend/src/main/java/com/example/governance/askdata/model/AskDataModelClient.java`
- Create: `backend/src/main/java/com/example/governance/askdata/model/AskDataModelController.java`
- Create: `backend/src/main/java/com/example/governance/askdata/AskDataConfiguration.java`
- Test: `backend/src/test/java/com/example/governance/askdata/AskDataModelStoreAndClientTest.java`

- [ ] **Step 1: Write the failing test**

```java
package com.example.governance.askdata;

import com.example.governance.askdata.model.AskDataModelClient;
import com.example.governance.askdata.model.AskDataModelModels.*;
import com.example.governance.askdata.model.AskDataModelStore;
import com.example.governance.assets.CredentialCipher;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AskDataModelStoreAndClientTest {
    @Test
    void encryptsAndMasksApiKeyAndSwitchesDefaultModel() throws Exception {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        jdbc.update("INSERT INTO departments(id,name) VALUES (1,'d')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (1,'admin','h',1,TRUE,'v')");
        var cipher = new CredentialCipher(Base64.getEncoder().encodeToString("01234567890123456789012345678901".getBytes(StandardCharsets.UTF_8)));
        var store = new AskDataModelStore(jdbc, new DataSourceTransactionManager(db), cipher);

        long id1 = store.create(new SaveModelRequest("DS", "CHAT", "DEEPSEEK", "https://api.deepseek.com/v1", "deepseek-chat", "sk-secret-123456", null, 0.1, 4096, 60, 6, 0.35, true), 1L);
        long id2 = store.create(new SaveModelRequest("Qwen", "CHAT", "VLLM", "http://127.0.0.1:8000/v1", "qwen", "", null, 0.1, 4096, 60, 6, 0.35, false), 1L);

        var view = store.findView(id1).orElseThrow();
        assertTrue(view.hasApiKey());
        assertFalse(view.apiKeyMasked().contains("secret"));
        assertTrue(view.apiKeyMasked().endsWith("3456"));
        assertEquals("sk-secret-123456", store.resolveRuntime(id1).apiKey());

        // Blank apiKey on update preserves old key
        store.update(id1, new SaveModelRequest("DS-Updated", "CHAT", "DEEPSEEK", "https://api.deepseek.com/v1", "deepseek-chat", "", null, 0.2, 4096, 60, 6, 0.35, true));
        assertEquals("sk-secret-123456", store.resolveRuntime(id1).apiKey());

        store.setDefault(id2);
        assertFalse(store.findView(id1).orElseThrow().isDefault());
        assertTrue(store.findView(id2).orElseThrow().isDefault());
    }

    @Test
    void callsMockOpenAiChatEmbeddingAndRerankEndpoints() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", ex -> {
            byte[] body = "{\"choices\":[{\"message\":{\"content\":\"SELECT 1\"}}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":4}}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.createContext("/v1/embeddings", ex -> {
            byte[] body = "{\"data\":[{\"index\":0,\"embedding\":[0.5,0.5,0.707]}]}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.createContext("/v1/rerank", ex -> {
            byte[] body = "{\"results\":[{\"index\":1,\"relevance_score\":0.92},{\"index\":0,\"relevance_score\":0.41}]}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            var client = new AskDataModelClient(new ObjectMapper());
            var chatRes = client.chatCompletion(new RuntimeModel(1L, "chat", "CHAT", base, "m", "k", null, 0.1, 1024, 15, 6, 0.35), List.of(new ChatMessage("user", "hi")));
            assertEquals("SELECT 1", chatRes.content());
            var vecs = client.embed(new RuntimeModel(2L, "emb", "EMBEDDING", base, "bge-m3", "k", null, 0.1, 1024, 15, 6, 0.35), List.of("hello"));
            assertEquals(3, vecs.get(0).size());
            var reranked = client.rerank(new RuntimeModel(3L, "rr", "RERANK", base, "bge-rr", "k", null, 0.1, 1024, 15, 6, 0.35), "q", List.of("doc0", "doc1"), 2);
            assertEquals(1, reranked.get(0).index());
            assertEquals(0.92, reranked.get(0).score(), 0.001);
        } finally {
            server.stop(0);
        }
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn -f backend/pom.xml test -Dtest=AskDataModelStoreAndClientTest`
Expected: FAIL with missing `AskDataModelModels`, `AskDataModelStore`, `AskDataModelClient`.

- [ ] **Step 3: Implement `AskDataModelModels`, `AskDataModelStore`, `AskDataModelClient`, `AskDataModelController`, and `AskDataConfiguration`**

Key implementation contracts:
- `AskDataModelModels`: records `ModelView`, `RuntimeModel`, `SaveModelRequest`, `ChatMessage(role, content)`, `ChatResult(content, promptTokens, completionTokens)`, `RerankScore(index, score)`, `ModelTestResult(success, latencyMs, embeddingDim, message)`, `PagedModels(items, total)`.
- `AskDataModelStore`:
  - Validates `modelType` in `{"CHAT", "EMBEDDING", "RERANK"}`, non-blank `name`/`baseUrl`/`modelName`, HTTP/HTTPS `baseUrl`.
  - Encrypts non-blank `apiKey` via `CredentialCipher.encrypt(...)`; masks returned `apiKeyMasked` (`sk-****` + last 4 chars); on update, keeps existing `api_key_encrypted` if request `apiKey` is null/blank.
  - `setDefault(id)` runs in `TransactionTemplate`: resets `is_default=FALSE` for same `model_type`, sets `is_default=TRUE, enabled=TRUE` for `id`, returns `boolean reindexRecommended` (`true` when `model_type == EMBEDDING`).
  - `findDefaultRuntime(String modelType)` returns enabled default (or first enabled model of that type if none explicitly marked default).
- `AskDataModelClient`:
  - Uses `java.net.http.HttpClient` with per-model `timeoutSeconds`.
  - `chatCompletion(RuntimeModel, List<ChatMessage>)`: POST `<normalizedBaseUrl>/chat/completions` (`stream=false`), parses `choices[0].message.content` and `usage`.
  - `chatStream(RuntimeModel, List<ChatMessage>, Consumer<String> onDelta)`: POST `<normalizedBaseUrl>/chat/completions` (`stream=true`), reads `data: {...}` SSE lines until `[DONE]`.
  - `embed(RuntimeModel, List<String> inputs)`: POST `<normalizedBaseUrl>/embeddings`, returns `List<List<Double>>` sorted by `index`.
  - `rerank(RuntimeModel, String query, List<String> documents, int topN)`: resolves URL (appends `/rerank` if `baseUrl` does not already end with `/rerank`), POST `{model, query, documents, top_n}`, returns `List<RerankScore>` sorted descending.
  - `probe(RuntimeModel)`: dispatches to short chat / single-text embed (returning `embeddingDim`) / 2-doc rerank, measuring latency in ms.
- `AskDataModelController` (`@RequestMapping("/api/askdata/models")`): GET list (paginated), POST create, PUT update, POST `/{id}/default`, POST `/{id}/test`, POST `/test-draft`, DELETE `/{id}`, all recording `AuditLog`.
- `AskDataConfiguration`: registers `AskDataModelStore`, `AskDataModelClient` beans (subsequent tasks add knowledge/rag/engine/chat/log beans here).

- [ ] **Step 4: Run test to verify it passes**

Run: `mvn -f backend/pom.xml test -Dtest=AskDataModelStoreAndClientTest`
Expected: PASS (2 tests passed).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/com/example/governance/askdata/
git add backend/src/test/java/com/example/governance/askdata/AskDataModelStoreAndClientTest.java
git commit -m "feat(askdata): add model management store and OpenAI/Embedding/Rerank client"
```

---

### Task 3: 知识目录树、知识条目存储与文档切片器

**Files:**
- Create: `backend/src/main/java/com/example/governance/askdata/knowledge/AskDataKnowledgeModels.java`
- Create: `backend/src/main/java/com/example/governance/askdata/knowledge/AskDataKnowledgeDirStore.java`
- Create: `backend/src/main/java/com/example/governance/askdata/knowledge/DocumentChunker.java`
- Create: `backend/src/main/java/com/example/governance/askdata/knowledge/AskDataKnowledgeStore.java`
- Modify: `backend/src/main/java/com/example/governance/askdata/AskDataConfiguration.java`
- Test: `backend/src/test/java/com/example/governance/askdata/DocumentChunkerAndStoreTest.java`

- [ ] **Step 1: Write the failing test**

```java
package com.example.governance.askdata;

import com.example.governance.askdata.knowledge.*;
import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DocumentChunkerAndStoreTest {
    @Test
    void chunksMarkdownWithOverlapAndPreservesContext() {
        String text = "# 第一章 区域划分\n\n" + "华东大区包含上海、江苏、浙江、安徽、福建。\n".repeat(20)
                + "\n## 第二章 口径说明\n\n" + "有效成交额需排除退款与测试订单。\n".repeat(15);
        var chunks = DocumentChunker.chunk(text, 220, 40);
        assertTrue(chunks.size() >= 3);
        assertTrue(chunks.stream().allMatch(c -> c.length() <= 260 && !c.isBlank()));
    }

    @Test
    void managesKnowledgeDirectoriesAndItemsWithCascadeChunks() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        jdbc.update("INSERT INTO departments(id,name) VALUES (1,'d')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (1,'admin','h',1,TRUE,'v')");
        var tx = new DataSourceTransactionManager(db);
        var dirs = new AskDataKnowledgeDirStore(jdbc, tx);
        var store = new AskDataKnowledgeStore(jdbc, tx, new ObjectMapper());

        long rootChild = dirs.create("销售主题", null, 1L);
        long itemId = store.create(new SaveKnowledgeRequest(rootChild, "TERM", "GMV", "SUM(pay_amount)", List.of("销售额", "成交额"), null, "GLOBAL", null, "全局通用", 500, 80, "MANUAL", true), 1L);
        assertThrows(IllegalStateException.class, () -> dirs.delete(rootChild));

        store.replaceChunks(itemId, List.of(new ChunkDraft(0, "GMV 销售额 SUM(pay_amount)", 12, 2L, 3, List.of(0.1, 0.2, 0.3))), 2L, "READY", null);
        var detail = store.find(itemId).orElseThrow();
        assertEquals("READY", detail.indexStatus());
        assertEquals(1, detail.chunkCount());

        store.deleteBatch(List.of(itemId));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM askdata_knowledge_chunks WHERE item_id=?", Integer.class, itemId));
        assertDoesNotThrow(() -> dirs.delete(rootChild));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn -f backend/pom.xml test -Dtest=DocumentChunkerAndStoreTest`
Expected: FAIL with missing classes in `askdata.knowledge`.

- [ ] **Step 3: Implement `AskDataKnowledgeModels`, `AskDataKnowledgeDirStore`, `DocumentChunker`, and `AskDataKnowledgeStore`**

Key contracts:
- `DocumentChunker.chunk(String content, int chunkSize, int overlap)`: splits by Markdown headings (`#`/`##`/`###`) and paragraph breaks (`\n\n`), merges short paragraphs up to `chunkSize` (clamp 100..2000), splits oversized paragraphs on sentence boundaries with `overlap` characters carried over.
- `AskDataKnowledgeDirStore`: `list()`, `create(name, parentId, userId)` (sibling duplicate check), `rename(id, name)`, `delete(id)` (throws `IllegalStateException` if child dirs or `askdata_knowledge_items` reference it), `sort(List<DirSortItem>)` (cycle detection).
- `AskDataKnowledgeStore`:
  - `buildIndexableText(KnowledgeItem)`: for `TERM` joins title + synonyms + content; for `SQL_EXAMPLE` uses title + content + sql_text; for `RULE` uses title + content; for `DOCUMENT` passes `content` to `DocumentChunker.chunk(...)`.
  - `list(...)` filters by `dirId` (including subtree IDs if requested), `itemType`, `scopeType`, `indexStatus`, `enabled`, `keyword`, with pagination.
  - `create(...)`, `update(...)`, `deleteBatch(List<Long> ids)`, `replaceChunks(...)`, `listAllChunksForIndex()`.
- Wire `AskDataKnowledgeDirStore` & `AskDataKnowledgeStore` in `AskDataConfiguration`.

- [ ] **Step 4: Run test to verify it passes**

Run: `mvn -f backend/pom.xml test -Dtest=DocumentChunkerAndStoreTest`
Expected: PASS (2 tests passed).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/com/example/governance/askdata/
git add backend/src/test/java/com/example/governance/askdata/DocumentChunkerAndStoreTest.java
git commit -m "feat(askdata): add knowledge directory tree, store, and document chunker"
```

---

### Task 4: 企业级 RAG 检索引擎与知识库 Controller

**Files:**
- Create: `backend/src/main/java/com/example/governance/askdata/rag/VectorIndexStore.java`
- Create: `backend/src/main/java/com/example/governance/askdata/rag/InMemoryVectorIndexStore.java`
- Create: `backend/src/main/java/com/example/governance/askdata/rag/SparseBm25Retriever.java`
- Create: `backend/src/main/java/com/example/governance/askdata/rag/AskDataRagPipeline.java`
- Create: `backend/src/main/java/com/example/governance/askdata/knowledge/AskDataKnowledgeController.java`
- Modify: `backend/src/main/java/com/example/governance/askdata/AskDataConfiguration.java`
- Test: `backend/src/test/java/com/example/governance/askdata/AskDataRagPipelineTest.java`

- [ ] **Step 1: Write the failing test**

```java
package com.example.governance.askdata;

import com.example.governance.askdata.knowledge.*;
import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.*;
import com.example.governance.askdata.model.AskDataModelClient;
import com.example.governance.askdata.model.AskDataModelModels.*;
import com.example.governance.askdata.model.AskDataModelStore;
import com.example.governance.askdata.rag.*;
import com.example.governance.assets.CredentialCipher;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AskDataRagPipelineTest {
    @Test
    void runsHybridRetrievalWithScopeFilteringRerankThresholdAndGracefulDegradation() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", ex -> {
            byte[] resp = "{\"data\":[{\"index\":0,\"embedding\":[1.0,0.0]}]}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, resp.length);
            ex.getResponseBody().write(resp);
            ex.close();
        });
        server.createContext("/v1/rerank", ex -> {
            byte[] resp = "{\"results\":[{\"index\":0,\"relevance_score\":0.91},{\"index\":1,\"relevance_score\":0.20}]}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, resp.length);
            ex.getResponseBody().write(resp);
            ex.close();
        });
        server.start();

        try {
            var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
            Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
            var jdbc = new JdbcTemplate(db);
            jdbc.update("INSERT INTO departments(id,name) VALUES (1,'d')");
            jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (1,'admin','h',1,TRUE,'v')");
            var tx = new DataSourceTransactionManager(db);
            var cipher = new CredentialCipher(Base64.getEncoder().encodeToString("01234567890123456789012345678901".getBytes(StandardCharsets.UTF_8)));
            var modelStore = new AskDataModelStore(jdbc, tx, cipher);
            var kbStore = new AskDataKnowledgeStore(jdbc, tx, new ObjectMapper());
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";

            long embId = modelStore.create(new SaveModelRequest("emb", "EMBEDDING", "CUSTOM", base, "bge-m3", "", 2, 0.1, 1024, 15, 6, 0.35, true), 1L);
            long rrId = modelStore.create(new SaveModelRequest("rr", "RERANK", "CUSTOM", base, "bge-rr", "", null, 0.1, 1024, 15, 6, 0.35, true), 1L);

            long gmvId = kbStore.create(new SaveKnowledgeRequest(null, "TERM", "有效成交额 GMV", "SUM(pay_amount)", List.of("销售额"), null, "BI_DATASET", 10L, "销售宽表", 500, 80, "MANUAL", true), 1L);
            long otherScopeId = kbStore.create(new SaveKnowledgeRequest(null, "TERM", "其他数据集术语", "SUM(cost)", List.of("成本"), null, "BI_DATASET", 99L, "无关表", 500, 80, "MANUAL", true), 1L);
            long noiseId = kbStore.create(new SaveKnowledgeRequest(null, "RULE", "物流退货规则", "退货率说明", List.of(), null, "GLOBAL", null, "全局通用", 500, 80, "MANUAL", true), 1L);

            var vectorIndex = new InMemoryVectorIndexStore(kbStore);
            var pipeline = new AskDataRagPipeline(kbStore, modelStore, new AskDataModelClient(new ObjectMapper()), vectorIndex);
            pipeline.reindexItem(gmvId);
            pipeline.reindexItem(otherScopeId);
            pipeline.reindexItem(noiseId);

            var result = pipeline.retrieve("统计销售额GMV", "BI_DATASET", 10L, 6);
            assertFalse(result.rerankDegraded());
            // otherScopeId filtered out by scope; noiseId filtered out by rerank threshold 0.35
            assertEquals(1, result.keptChunks().size());
            assertEquals(gmvId, result.keptChunks().get(0).itemId());
            assertTrue(result.allCandidates().stream().noneMatch(c -> c.itemId() == otherScopeId));

            // Disable rerank model -> graceful degradation to RRF
            modelStore.update(rrId, new SaveModelRequest("rr", "RERANK", "CUSTOM", base, "bge-rr", "", null, 0.1, 1024, 15, 6, 0.35, false));
            jdbc.update("UPDATE askdata_models SET enabled=FALSE WHERE id=?", rrId);
            var degraded = pipeline.retrieve("统计销售额GMV", "BI_DATASET", 10L, 6);
            assertTrue(degraded.rerankDegraded());
            assertFalse(degraded.keptChunks().isEmpty());
        } finally {
            server.stop(0);
        }
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn -f backend/pom.xml test -Dtest=AskDataRagPipelineTest`
Expected: FAIL with missing `VectorIndexStore`, `InMemoryVectorIndexStore`, `SparseBm25Retriever`, `AskDataRagPipeline`.

- [ ] **Step 3: Implement `VectorIndexStore`, `InMemoryVectorIndexStore`, `SparseBm25Retriever`, `AskDataRagPipeline`, and `AskDataKnowledgeController`**

Key contracts:
- `SparseBm25Retriever`: tokenizes CJK character bigrams/unigrams + ASCII lowercase words, applies `BM25 (k1=1.5, b=0.75)` over scoped enabled chunks.
- `InMemoryVectorIndexStore`: thread-safe `ConcurrentHashMap<Long, IndexedChunk>` lazy-loaded from `askdata_knowledge_chunks`, updated incrementally on `upsertItemChunks` / `removeItems` / `reloadAll()`, filters by `embeddingModelId` & chunk ID set, computes cosine similarity.
- `AskDataRagPipeline`:
  1. `reindexItem(itemId)` & `reindexAll()` (updates `index_status` `INDEXING` → `READY`/`FAILED`, calls default `EMBEDDING` model in batches of 16; if no `EMBEDDING` model is configured, stores text chunks with empty embedding and `index_status='PENDING'` so BM25 still works).
  2. `retrieve(query, scopeType, scopeId, topN)`:
     - Scope prefilter (`enabled=TRUE` & `(GLOBAL or matching scopeType+scopeId)`).
     - Runs Dense top-20 (when default `EMBEDDING` model available) + Sparse BM25 top-20.
     - Fuses with RRF `1.0 / (60.0 + rank)` → top 15 candidates.
     - Calls default `RERANK` model if enabled; applies `scoreThreshold` & `topN` limit; catches client/timeout exceptions to set `rerankDegraded=true` and fallback cleanly.
- `AskDataKnowledgeController` (`/api/askdata/knowledge/**`): exposes dirs CRUD/sort, knowledge paginated list, create/update, multipart `.md`/`.txt` doc import, batch delete, single/all reindex, `/test-sql` (using `AskDataSqlValidator` + `AskDataQueryExecutor`), and `/retrieval-debug`.

- [ ] **Step 4: Run test to verify it passes**

Run: `mvn -f backend/pom.xml test -Dtest=AskDataRagPipelineTest`
Expected: PASS (1 test passed).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/com/example/governance/askdata/
git add backend/src/test/java/com/example/governance/askdata/AskDataRagPipelineTest.java
git commit -m "feat(askdata): add enterprise hybrid RAG pipeline with Embedding, BM25, RRF, and Rerank"
```

---

### Task 5: NL2SQL 安全校验、双轨 Schema 解析与查询执行器

**Files:**
- Create: `backend/src/main/java/com/example/governance/askdata/engine/AskDataSqlValidator.java`
- Create: `backend/src/main/java/com/example/governance/askdata/engine/AskDataSchemaResolver.java`
- Create: `backend/src/main/java/com/example/governance/askdata/engine/AskDataQueryExecutor.java`
- Create: `backend/src/main/java/com/example/governance/askdata/engine/ChartRecommender.java`
- Modify: `backend/src/main/java/com/example/governance/askdata/AskDataConfiguration.java`
- Test: `backend/src/test/java/com/example/governance/askdata/AskDataSqlValidatorAndChartTest.java`

- [ ] **Step 1: Write the failing test**

```java
package com.example.governance.askdata;

import com.example.governance.askdata.engine.AskDataSqlValidator;
import com.example.governance.askdata.engine.ChartRecommender;
import com.example.governance.bi.engine.BiDialect;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AskDataSqlValidatorAndChartTest {
    @Test
    void allowsSingleSelectOrWithAndInjectsLimit() {
        String sql = AskDataSqlValidator.validateAndWrapLimit("SELECT region, SUM(amount) AS total FROM orders GROUP BY region;", BiDialect.MYSQL, 1000);
        assertTrue(sql.contains("LIMIT 1000"));
        String cte = AskDataSqlValidator.validateAndWrapLimit("WITH t AS (SELECT id FROM orders) SELECT * FROM t LIMIT 50", BiDialect.MYSQL, 1000);
        assertFalse(cte.endsWith("LIMIT 1000"));
    }

    @Test
    void blocksWritesDdlMultiStatementsAndDangerousFunctions() {
        assertThrows(SecurityException.class, () -> AskDataSqlValidator.validateAndWrapLimit("DELETE FROM orders WHERE id=1", BiDialect.MYSQL, 1000));
        assertThrows(SecurityException.class, () -> AskDataSqlValidator.validateAndWrapLimit("DROP TABLE orders", BiDialect.MYSQL, 1000));
        assertThrows(SecurityException.class, () -> AskDataSqlValidator.validateAndWrapLimit("SELECT 1; DELETE FROM orders", BiDialect.MYSQL, 1000));
        assertThrows(SecurityException.class, () -> AskDataSqlValidator.validateAndWrapLimit("SELECT SLEEP(10)", BiDialect.MYSQL, 1000));
    }

    @Test
    void recommendsLineBarPieKpiAndTableCharts() {
        var kpi = ChartRecommender.recommend(List.of(new ChartRecommender.ColumnMeta("gmv", "NUMBER")), List.of(Map.of("gmv", 12345)));
        assertEquals("KPI", kpi.chartType());
        var line = ChartRecommender.recommend(
                List.of(new ChartRecommender.ColumnMeta("stat_month", "TIME"), new ChartRecommender.ColumnMeta("gmv", "NUMBER")),
                List.of(Map.of("stat_month", "2026-01", "gmv", 100), Map.of("stat_month", "2026-02", "gmv", 120)));
        assertEquals("LINE", line.chartType());
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn -f backend/pom.xml test -Dtest=AskDataSqlValidatorAndChartTest`
Expected: FAIL with missing `AskDataSqlValidator`, `ChartRecommender`.

- [ ] **Step 3: Implement `AskDataSqlValidator`, `AskDataSchemaResolver`, `AskDataQueryExecutor`, `ChartRecommender`**

Key contracts:
- `AskDataSqlValidator`:
  - Strips optional trailing `;` and markdown code fences if LLM emitted them; parses via `CCJSqlParserUtil.parseStatements(...)` → rejects if count != 1 or statement is not `Select` (`PlainSelect`, `SetOperationList`, `WithItem` + `Select`); reuses `BiSqlGuard` dangerous function / `INTO OUTFILE` checks; throws `SecurityException` on any write/DDL/multi-statement/dangerous function.
  - Wraps query without `LIMIT` / `FETCH` / `TOP` in `SELECT * FROM (<sql>) _askdata_q LIMIT <maxRows>` (or dialect `BiDialect.wrapLimit`).
- `AskDataSchemaResolver`:
  - For `BI_DATASET`: loads `DatasetDetail` from `BiDatasetStore`, formats fields (`displayName`, `originName`, `dataType`, `fieldGroup`, `expression`) + SQL dialect into structured schema prompt context.
  - For `DATA_SOURCE`: loads `DataSourceDefinition` from `DataSourceStore`, uses `DatabaseInspector.columns(...)` on selected 1..10 tables to format table + column DDL summary.
- `AskDataQueryExecutor`:
  - Enforces 30-second query timeout and max 1000 rows preview;
  - For `BI_DATASET`: resolves dataset underlying SQL via `BiDatasetSqlBuilder` and executes wrapped validated SQL on `ExecutionDataSourceProvider` (for `SINGLE_SOURCE`) or Calcite `BiQueryEngine` path (for `FEDERATED`).
  - For `DATA_SOURCE`: executes validated read-only SQL via `ExecutionDataSourceProvider.get(sourceId)` with `stmt.setQueryTimeout(30)`.
- `ChartRecommender`: detects single-row single-metric → `KPI`, time-like column + numeric → `LINE`, categorical + <= 8 rows + 1 numeric → `PIE`, categorical + numeric → `BAR`, multi-column detail → `TABLE`.

- [ ] **Step 4: Run test to verify it passes**

Run: `mvn -f backend/pom.xml test -Dtest=AskDataSqlValidatorAndChartTest`
Expected: PASS (3 tests passed).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/com/example/governance/askdata/
git add backend/src/test/java/com/example/governance/askdata/AskDataSqlValidatorAndChartTest.java
git commit -m "feat(askdata): add read-only SQL guard, dual-track schema resolver, executor, and chart recommender"
```

---

### Task 6: 会话存储、SSE 流式问数编排与问答日志闭环

**Files:**
- Create: `backend/src/main/java/com/example/governance/askdata/chat/AskDataSessionStore.java`
- Create: `backend/src/main/java/com/example/governance/askdata/chat/AskDataChatOrchestrator.java`
- Create: `backend/src/main/java/com/example/governance/askdata/chat/AskDataChatController.java`
- Create: `backend/src/main/java/com/example/governance/askdata/log/AskDataLogStore.java`
- Create: `backend/src/main/java/com/example/governance/askdata/log/AskDataLogController.java`
- Modify: `backend/src/main/java/com/example/governance/askdata/AskDataConfiguration.java`
- Test: `backend/src/test/java/com/example/governance/askdata/AskDataChatAndLogTest.java`

- [ ] **Step 1: Write the failing test**

```java
package com.example.governance.askdata;

import com.example.governance.askdata.chat.*;
import com.example.governance.askdata.engine.*;
import com.example.governance.askdata.knowledge.*;
import com.example.governance.askdata.log.*;
import com.example.governance.askdata.model.*;
import com.example.governance.askdata.model.AskDataModelModels.SaveModelRequest;
import com.example.governance.askdata.rag.*;
import com.example.governance.assets.CredentialCipher;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AskDataChatAndLogTest {
    @Test
    void executesSqlRetryOnErrorBlocksWritesAndPromotesFeedbackToKnowledge() throws Exception {
        var chatCalls = new AtomicInteger(0);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", ex -> {
            int call = chatCalls.incrementAndGet();
            String reqBody = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String reply;
            if (reqBody.contains("删除")) {
                reply = "{\"sql\":\"DELETE FROM orders\",\"followup\":[]}";
            } else if (call == 1) {
                reply = "{\"sql\":\"SELECT bad_col FROM users\",\"followup\":[]}";
            } else if (call == 2) {
                reply = "{\"sql\":\"SELECT username, COUNT(*) AS cnt FROM users GROUP BY username\",\"followup\":[\"按部门统计人数\"]}";
            } else {
                reply = "共有 1 名有效用户 admin。";
            }
            String json = "{\"choices\":[{\"message\":{\"content\":" + new ObjectMapper().writeValueAsString(reply) + "}}],\"usage\":{\"prompt_tokens\":50,\"completion_tokens\":20}}";
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        server.start();

        try {
            var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
            Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
            var jdbc = new JdbcTemplate(db);
            jdbc.update("INSERT INTO departments(id,name) VALUES (1,'d')");
            jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (1,'admin','h',1,TRUE,'v')");
            var tx = new DataSourceTransactionManager(db);
            var mapper = new ObjectMapper();
            var cipher = new CredentialCipher(Base64.getEncoder().encodeToString("01234567890123456789012345678901".getBytes(StandardCharsets.UTF_8)));
            var modelStore = new AskDataModelStore(jdbc, tx, cipher);
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            long chatId = modelStore.create(new SaveModelRequest("chat", "CHAT", "CUSTOM", base, "deepseek-chat", "", null, 0.1, 2048, 15, 6, 0.35, true), 1L);

            var kbStore = new AskDataKnowledgeStore(jdbc, tx, mapper);
            var vectorIndex = new InMemoryVectorIndexStore(kbStore);
            var client = new AskDataModelClient(mapper);
            var rag = new AskDataRagPipeline(kbStore, modelStore, client, vectorIndex);
            var sessionStore = new AskDataSessionStore(jdbc, tx, mapper);
            var logStore = new AskDataLogStore(jdbc, tx, mapper, kbStore, rag);

            // Stub executor backed directly by H2 test datasource
            AskDataQueryExecutor executor = new AskDataQueryExecutor(null, null, null, null, (sourceId, sql) -> jdbc.queryForList(sql));
            var schemaResolver = new AskDataSchemaResolver(null, null, null) {
                @Override public ResolvedSchema resolve(String targetType, long targetId, List<String> tables) {
                    return new ResolvedSchema("用户测试库", com.example.governance.bi.engine.BiDialect.H2, "Table users(id, username)");
                }
            };

            var orchestrator = new AskDataChatOrchestrator(sessionStore, modelStore, client, rag, schemaResolver, executor, mapper);
            long sessionId = sessionStore.create(1L, "统计用户数", "DATA_SOURCE", 1L, List.of("users"), chatId);
            var events = new ArrayList<String>();
            var msg = orchestrator.ask(sessionId, 1L, "admin", "统计各用户名数量", "DATA_SOURCE", 1L, List.of("users"), chatId, (ev, data) -> events.add(ev));
            assertEquals("SUCCESS", msg.status());
            assertNotNull(msg.retriedSql());
            assertTrue(events.contains("result"));

            // Downvote and promote to knowledge base
            sessionStore.submitFeedback(msg.id(), 1L, "DOWN", "需要补充SQL样例");
            long promotedKbId = logStore.promoteToKnowledge(msg.id(), "统计各用户名数量", msg.retriedSql(), "DATA_SOURCE", 1L, "用户测试库", 1L);
            assertTrue(promotedKbId > 0);
            assertEquals("PROMOTED", logStore.find(msg.id()).orElseThrow().feedbackStatus());

            // Dangerous write SQL must be BLOCKED
            var blocked = orchestrator.ask(sessionId, 1L, "admin", "帮我删除所有订单", "DATA_SOURCE", 1L, List.of("users"), chatId, (ev, data) -> {});
            assertEquals("BLOCKED", blocked.status());
        } finally {
            server.stop(0);
        }
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn -f backend/pom.xml test -Dtest=AskDataChatAndLogTest`
Expected: FAIL with missing `AskDataSessionStore`, `AskDataChatOrchestrator`, `AskDataLogStore`.

- [ ] **Step 3: Implement `AskDataSessionStore`, `AskDataChatOrchestrator`, `AskDataChatController`, `AskDataLogStore`, `AskDataLogController`**

Key contracts:
- `AskDataChatOrchestrator`:
  - Fetches recent 4 turns from `askdata_messages` for multi-turn query rewriting;
  - Calls `AskDataRagPipeline.retrieve(...)`;
  - Calls `AskDataModelClient.chatCompletion(...)` requesting strict JSON `{ "sql": "...", "followup": [...] }` with system prompt enforcing read-only `SELECT` and retrieved terminology/rules/SQL examples;
  - Validates via `AskDataSqlValidator`: `SecurityException` marks `status = "BLOCKED"` and persists audit record immediately;
  - Executes via `AskDataQueryExecutor`; on SQL execution `SQLException`, sends error message + original schema back to LLM for **at most 1 retry** (`retried_sql`);
  - Computes `ChartRecommender.recommend(...)`, streams natural language conclusion via `AskDataModelClient.chatStream(...)` (falling back to non-stream summary if mock/server returns plain JSON), emits SSE events (`stage`, `retrieval`, `sql`, `result`, `delta`, `done`), and persists complete row in `askdata_messages`.
- `AskDataChatController` (`/api/askdata/**`):
  - `GET /targets`: lists visible `BI_DATASET` tree & `DATA_SOURCE` list;
  - `GET /targets/sources/{id}/tables`: delegates to `DatabaseInspector`;
  - `POST /chat/stream`: returns `SseEmitter(120_000L)` executing orchestrator asynchronously;
  - `GET /messages/{id}/export`: exports `.xlsx` via `XSSFWorkbook` (consistent with `BiExcelExporter`).
- `AskDataLogController` (`/api/askdata/logs/**`): stats, paginated search, detail, `promote`, `feedback-status`, batch delete + `AuditLog`.

- [ ] **Step 4: Run test to verify it passes**

Run: `mvn -f backend/pom.xml test -Dtest=AskDataChatAndLogTest`
Expected: PASS (1 test passed).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/com/example/governance/askdata/
git add backend/src/test/java/com/example/governance/askdata/AskDataChatAndLogTest.java
git commit -m "feat(askdata): add SSE chat orchestrator, session store, and audit log promotion"
```

---

### Task 7: 前端菜单图标、路由接入与统一 API / 图表组件

**Files:**
- Modify: `frontend/src/menu-icons.js`
- Modify: `frontend/src/App.vue`
- Create: `frontend/src/askdata/askdata-api.js`
- Create: `frontend/src/askdata/AskDataChartRenderer.vue`

- [ ] **Step 1: Register 5 menu icons in `frontend/src/menu-icons.js`**

Add keys `askdata`, `askdataChat`, `askdataKnowledge`, `askdataModel`, `askdataLog` to `menuIconPaths` and `labels` with 24×24 SVG paths matching the existing icon stroke style.

- [ ] **Step 2: Create `frontend/src/askdata/askdata-api.js`**

Implement `askdataRequest(path, options)`, `askdataWrite(path, method, body)` (reusing `authorizedRequest` & `sessionExpired` from `../auth.js`), `askdataUpload(path, formData)`, `askdataDownload(path, filename)`, and `askdataStream(path, payload, { onEvent, signal })` that posts JSON with CSRF token and parses `event:` / `data:` SSE frames incrementally from `response.body.getReader()`.

- [ ] **Step 3: Create `frontend/src/askdata/AskDataChartRenderer.vue`**

Implement chart rendering with `echarts` (`KPI` big-number card, `LINE`, `BAR`, `PIE`, and `TABLE` `el-table` fallback) + top-right switch bar allowing user to toggle between chart types and detail table, with `ResizeObserver` responsive resize.

- [ ] **Step 4: Wire `askdata` section into `frontend/src/App.vue`**

Import `AskDataChat`, `AskDataKnowledge`, `AskDataModels`, `AskDataLogs` from `./askdata/...` and add:
```vue
<div v-else-if="section === 'askdata'" class="content">
  <AskDataKnowledge v-if="groupPages.askdata === 'knowledge'" />
  <AskDataModels v-else-if="groupPages.askdata === 'models'" />
  <AskDataLogs v-else-if="groupPages.askdata === 'logs'" />
  <AskDataChat v-else />
</div>
```

- [ ] **Step 5: Verify frontend syntax compiles** (after placeholder stub or deferred to Task 10; create minimal SFC shells or build after Task 10)

Commit `menu-icons.js`, `askdata-api.js`, `AskDataChartRenderer.vue` now:
```bash
git add frontend/src/menu-icons.js frontend/src/askdata/askdata-api.js frontend/src/askdata/AskDataChartRenderer.vue
git commit -m "feat(askdata): add menu icons, SSE API client, and ECharts renderer"
```

---

### Task 8: 前端「模型管理」与「问答日志」页面

**Files:**
- Create: `frontend/src/askdata/AskDataModels.vue`
- Create: `frontend/src/askdata/AskDataLogs.vue`

- [ ] **Step 1: Implement `frontend/src/askdata/AskDataModels.vue`**

Strictly follow `AGENTS.md`:
- Left-right `.toolbar.list-query-toolbar`: left = keyword input (Enter to search), modelType select (`CHAT`/`EMBEDDING`/`RERANK`), enabled select,「查询」button; right = 「新增」, circular refresh button.
- Table showing: 模型名称, 模型类型 tag, 厂商预设, Model ID & Base URL, 核心参数 (Temp/MaxTokens or 维度 or Top-N/阈值), 最近连通测试结果与耗时, 默认模型 tag /「设为默认」按钮, 启停开关, 操作（测试连接 / 编辑 / 删除）.
- Dialog supporting preset auto-fill (`DeepSeek`, `通义千问`, `OpenAI`, `SiliconFlow`, `Ollama`, `vLLM`, `Xinference`, `自定义`), masked API key preservation when left empty on edit, type-specific fields, and 「测试连接」button inside dialog (`POST /api/askdata/models/test-draft`).
- Switching default `EMBEDDING` model prompts `ElMessageBox.confirm` asking whether to jump to knowledge base to rebuild vector index (`reindexRecommended`).
- Disable & delete actions strictly use `ElMessageBox.confirm(..., { type: 'warning' })`.
- Full-height workspace with bottom-aligned `el-pagination`.

- [ ] **Step 2: Implement `frontend/src/askdata/AskDataLogs.vue`**

Strictly follow `AGENTS.md`:
- Top 4 compact KPI cards (今日问答数、SQL 成功率、平均耗时、待处理点踩数 — clicking待处理点踩 filters list).
- Left-right `.toolbar.list-query-toolbar`: left = keyword, status select, feedback filter, 「查询」button; right = 「批量删除」「刷新」.
- Table + bottom pagination + Detail Drawer (showing rewritten question, RAG retrieval scores, initial/retried SQL, error stack, summary).
- 「沉淀到知识库」Dialog: pre-fills question, SQL, target scope; allows editing + 「试跑验证」SQL before calling `POST /api/askdata/logs/{id}/promote`.
- Batch/single delete uses `ElMessageBox.confirm` (`type: 'warning'`).

- [ ] **Step 3: Commit**

```bash
git add frontend/src/askdata/AskDataModels.vue frontend/src/askdata/AskDataLogs.vue
git commit -m "feat(askdata): add model management and audit log Vue views"
```

---

### Task 9: 前端「知识库」页面（复用 `DirectoryTree.vue` 与企业级召回调试抽屉）

**Files:**
- Create: `frontend/src/askdata/AskDataKnowledge.vue`

- [ ] **Step 1: Implement `frontend/src/askdata/AskDataKnowledge.vue`**

Strictly follow `AGENTS.md` and `directory-panel.css`:
- Left panel: directly reuse `<DirectoryTree :directories="dirs" root-label="知识目录" :selected="selectedDirId" ... />` with `import '../directory-panel.css'`, supporting create/rename/delete/sort via `/api/askdata/knowledge/dirs`.
- Right panel:
  - 4 Business Tabs (`TERM` 业务术语与口径 / `SQL_EXAMPLE` 标准问答 SQL / `RULE` 业务规则与约束 / `DOCUMENT` 参考文档切片) — each Tab displays tailored columns and dedicated Add/Edit dialog fields (`SQL_EXAMPLE` dialog includes「SQL 试跑验证」calling `POST /api/askdata/knowledge/test-sql`; `DOCUMENT` supports `.md`/`.txt` file upload + `chunkSize`/`chunkOverlap` tuning).
  - Left-right toolbar: left = keyword (Enter to search), indexStatus select,「查询」button; right = 「召回测试」「重建向量索引」「导入文档」（on Document tab）「批量删除」「新增」「刷新」.
  - Table shows `indexStatus` (`READY` / `INDEXING` / `PENDING` / `FAILED` with error tooltip), `chunkCount`, `scopeName`, `sourceType`, `enabled` switch, row actions (编辑 / 重索引 / 删除).
  - Bottom-aligned `el-pagination`.
  - Slide-out Drawer「企业级知识召回与精排调试」: query input, scope selector, calls `POST /api/askdata/knowledge/retrieval-debug`, renders candidate cards with 4 score boxes (`BM25 词法分`, `Embedding 向量分`, `RRF 融合分`, `Rerank 精排分`) and kept/filtered status + degradation warning banner if fallback occurred.
  - All deletes / batch deletes use `ElMessageBox.confirm(..., { type: 'warning' })`.

- [ ] **Step 2: Commit**

```bash
git add frontend/src/askdata/AskDataKnowledge.vue
git commit -m "feat(askdata): add enterprise knowledge base view with DirectoryTree and RAG debug drawer"
```

---

### Task 10: 前端「智能问数」工作台、路由整合与全量验证验收

**Files:**
- Create: `frontend/src/askdata/AskDataChat.vue`
- Modify: `frontend/src/App.vue` (if not committed in Task 7)

- [ ] **Step 1: Implement `frontend/src/askdata/AskDataChat.vue`**

Strictly follow `AGENTS.md` and `directory-panel.css`:
- Left panel: `.directory-pane.catalog-panel` matching `.catalog-header`（「历史会话」+「按会话浏览」+「+ 新建」button）and `.catalog-search` (magnifying glass icon + instant filter), grouped by 今天 / 近 7 天 / 更早, active session highlighted with `inset 3px 0 #438fd6`, rename & delete via `ElMessageBox.confirm`.
- Right main workspace:
  - Top context bar: dual-track switch (`BI 数据集` vs `数据源直连`), dataset or datasource+multi-table (max 10) picker, optional chat model override selector, RAG readiness badge.
  - Message stream: empty state with schema summary & clickable sample prompts; AI response bubble with collapsible 思考与执行过程 (stage timeline, retrieved RAG chips with rerank scores, read-only SQL block + copy, execution ms & rows, retry diff if retried), `<AskDataChartRenderer />`, streamed Markdown/text summary, and action bar (`👍`/`👎` with optional note dialog, 导出 Excel, clickable follow-up pills).
  - Bottom composer: multi-line textarea (`Enter` sends, `Shift+Enter` newline), Send / Stop (aborts `AbortController`) buttons.

- [ ] **Step 2: Run full backend test suite**

Run: `mvn -f backend/pom.xml test`
Expected: All existing + new `askdata` unit tests PASS with 0 failures.

- [ ] **Step 3: Run frontend production build**

Run: `npm --prefix frontend run build`
Expected: `vite build` succeeds with 0 errors and emits production bundle into `frontend/dist`.

- [ ] **Step 4: Commit**

```bash
git add frontend/src/App.vue frontend/src/askdata/AskDataChat.vue
git commit -m "feat(askdata): add intelligent data Q&A chat workbench and wire App navigation"
```

---

## Plan Self-Review

1. **Spec Coverage**:
   - 一级 + 4 二级菜单（V54 H2 & MySQL）、16 个权限码、`menu-icons.js`、`App.vue` → Covered in Task 1 & Task 7.
   - 双轨底座（BI 数据集 + 数据源直连）→ Covered in Task 5, Task 6, Task 10.
   - OpenAI 兼容三类模型（`CHAT`/`EMBEDDING`/`RERANK`）+ `CredentialCipher` 加密脱敏 → Covered in Task 2 & Task 8.
   - 企业级知识库（4 类知识、目录树 `DirectoryTree.vue`、Chunker、Dense + BM25 + RRF + Rerank + 优雅降级 + 召回调试抽屉）→ Covered in Task 3, Task 4, Task 9.
   - 问答日志统计、审计详情、点踩一键沉淀知识库 → Covered in Task 6 & Task 8.
   - NL2SQL 只读安全校验、自动 LIMIT 1000、30s 超时、报错重试 1 次 → Covered in Task 5 & Task 6.
2. **Placeholder Scan**: Zero `TBD`/`TODO` or deferred placeholders.
3. **Consistency**: All table names, permission codes, route patterns (`/api/askdata/**`), and Vue component names match `docs/superpowers/specs/2026-12-07-askdata-module-design.md`.
