CREATE TABLE askdata_models (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(128) NOT NULL,
    model_type VARCHAR(24) NOT NULL,
    provider_preset VARCHAR(64) NOT NULL,
    base_url VARCHAR(512) NOT NULL,
    model_name VARCHAR(160) NOT NULL,
    api_key_encrypted LONGTEXT,
    embedding_dim INTEGER,
    temperature DOUBLE NOT NULL DEFAULT 0.1,
    max_tokens INTEGER NOT NULL DEFAULT 4096,
    timeout_seconds INTEGER NOT NULL DEFAULT 60,
    top_n INTEGER NOT NULL DEFAULT 6,
    score_threshold DOUBLE NOT NULL DEFAULT 0.35,
    is_default TINYINT(1) NOT NULL DEFAULT 0,
    enabled TINYINT(1) NOT NULL DEFAULT 1,
    last_test_status VARCHAR(24) NOT NULL DEFAULT 'UNTESTED',
    last_test_latency_ms INTEGER,
    last_test_message VARCHAR(500),
    created_by BIGINT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_askdata_models_created_by FOREIGN KEY (created_by) REFERENCES users(id),
    CONSTRAINT chk_askdata_model_type CHECK (model_type IN ('CHAT', 'EMBEDDING', 'RERANK'))
);
CREATE INDEX idx_askdata_models_type_default ON askdata_models(model_type, is_default, enabled);

CREATE TABLE askdata_knowledge_dirs (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    parent_id BIGINT,
    name VARCHAR(128) NOT NULL,
    sort_order INTEGER NOT NULL DEFAULT 0,
    created_by BIGINT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_askdata_kb_dirs_parent FOREIGN KEY (parent_id) REFERENCES askdata_knowledge_dirs(id),
    CONSTRAINT fk_askdata_kb_dirs_created_by FOREIGN KEY (created_by) REFERENCES users(id)
);
CREATE INDEX idx_askdata_kb_dirs_parent ON askdata_knowledge_dirs(parent_id, sort_order);

CREATE TABLE askdata_knowledge_items (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    dir_id BIGINT,
    item_type VARCHAR(24) NOT NULL,
    title VARCHAR(255) NOT NULL,
    content LONGTEXT NOT NULL,
    synonyms_json LONGTEXT NOT NULL DEFAULT ('[]'),
    sql_text LONGTEXT,
    scope_type VARCHAR(24) NOT NULL DEFAULT 'GLOBAL',
    scope_id BIGINT,
    scope_name VARCHAR(160) NOT NULL DEFAULT '全局通用',
    chunk_size INTEGER NOT NULL DEFAULT 500,
    chunk_overlap INTEGER NOT NULL DEFAULT 80,
    chunk_count INTEGER NOT NULL DEFAULT 0,
    index_status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
    index_error VARCHAR(1000),
    embedding_model_id BIGINT,
    indexed_at TIMESTAMP NULL,
    source_type VARCHAR(24) NOT NULL DEFAULT 'MANUAL',
    enabled TINYINT(1) NOT NULL DEFAULT 1,
    created_by BIGINT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_askdata_kb_items_dir FOREIGN KEY (dir_id) REFERENCES askdata_knowledge_dirs(id),
    CONSTRAINT fk_askdata_kb_items_created_by FOREIGN KEY (created_by) REFERENCES users(id),
    CONSTRAINT chk_askdata_kb_item_type CHECK (item_type IN ('TERM', 'SQL_EXAMPLE', 'RULE', 'DOCUMENT')),
    CONSTRAINT chk_askdata_kb_scope_type CHECK (scope_type IN ('GLOBAL', 'BI_DATASET', 'DATA_SOURCE')),
    CONSTRAINT chk_askdata_kb_index_status CHECK (index_status IN ('PENDING', 'INDEXING', 'READY', 'FAILED')),
    CONSTRAINT chk_askdata_kb_source_type CHECK (source_type IN ('MANUAL', 'DOC_IMPORT', 'LOG_PROMOTED'))
);
CREATE INDEX idx_askdata_kb_dir_type ON askdata_knowledge_items(dir_id, item_type, enabled);

CREATE TABLE askdata_knowledge_chunks (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    item_id BIGINT NOT NULL,
    chunk_index INTEGER NOT NULL,
    chunk_text LONGTEXT NOT NULL,
    token_count INTEGER NOT NULL DEFAULT 0,
    embedding_model_id BIGINT,
    embedding_dim INTEGER,
    embedding_json LONGTEXT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_askdata_chunks_item FOREIGN KEY (item_id) REFERENCES askdata_knowledge_items(id) ON DELETE CASCADE
);
CREATE INDEX idx_askdata_chunks_item ON askdata_knowledge_chunks(item_id, chunk_index);

CREATE TABLE askdata_sessions (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    title VARCHAR(255) NOT NULL,
    target_type VARCHAR(24) NOT NULL,
    target_id BIGINT NOT NULL,
    target_tables_json LONGTEXT NOT NULL DEFAULT ('[]'),
    model_id BIGINT,
    user_id BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_askdata_sessions_user FOREIGN KEY (user_id) REFERENCES users(id),
    CONSTRAINT chk_askdata_session_target CHECK (target_type IN ('BI_DATASET', 'DATA_SOURCE'))
);
CREATE INDEX idx_askdata_sessions_user ON askdata_sessions(user_id, updated_at);

CREATE TABLE askdata_messages (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    session_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    username VARCHAR(64) NOT NULL,
    target_type VARCHAR(24) NOT NULL,
    target_id BIGINT NOT NULL,
    target_name VARCHAR(160) NOT NULL,
    model_name VARCHAR(160) NOT NULL DEFAULT '',
    question LONGTEXT NOT NULL,
    rewritten_question LONGTEXT,
    retrieved_chunks_json LONGTEXT,
    generated_sql LONGTEXT,
    retried_sql LONGTEXT,
    chart_spec_json LONGTEXT,
    result_preview_json LONGTEXT,
    answer_summary LONGTEXT,
    followup_questions_json LONGTEXT,
    row_count INTEGER NOT NULL DEFAULT 0,
    rag_ms INTEGER NOT NULL DEFAULT 0,
    llm_ms INTEGER NOT NULL DEFAULT 0,
    sql_ms INTEGER NOT NULL DEFAULT 0,
    total_ms INTEGER NOT NULL DEFAULT 0,
    prompt_tokens INTEGER NOT NULL DEFAULT 0,
    completion_tokens INTEGER NOT NULL DEFAULT 0,
    status VARCHAR(24) NOT NULL,
    error_message LONGTEXT,
    feedback VARCHAR(16),
    feedback_note VARCHAR(500),
    feedback_status VARCHAR(24) NOT NULL DEFAULT 'NONE',
    promoted_knowledge_id BIGINT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_askdata_messages_session FOREIGN KEY (session_id) REFERENCES askdata_sessions(id) ON DELETE CASCADE,
    CONSTRAINT fk_askdata_messages_user FOREIGN KEY (user_id) REFERENCES users(id),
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
