CREATE TABLE agent_sessions (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    title VARCHAR(255) NOT NULL,
    pinned TINYINT(1) NOT NULL DEFAULT 0,
    model_id BIGINT,
    context_json LONGTEXT,
    summary_text LONGTEXT,
    last_message_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_agent_sessions_user FOREIGN KEY (user_id) REFERENCES users(id)
);
CREATE INDEX idx_agent_sessions_user_time ON agent_sessions(user_id, pinned, last_message_at);

CREATE TABLE agent_runs (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    session_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    status VARCHAR(32) NOT NULL,
    checkpoint_json LONGTEXT,
    step_count INTEGER NOT NULL DEFAULT 0,
    error_message LONGTEXT,
    started_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finished_at TIMESTAMP NULL,
    CONSTRAINT fk_agent_runs_session FOREIGN KEY (session_id) REFERENCES agent_sessions(id) ON DELETE CASCADE,
    CONSTRAINT fk_agent_runs_user FOREIGN KEY (user_id) REFERENCES users(id),
    CONSTRAINT chk_agent_runs_status CHECK (status IN ('RUNNING','WAITING_CONFIRM','COMPLETED','CANCELLED','FAILED'))
);
CREATE INDEX idx_agent_runs_session_status ON agent_runs(session_id, status);

CREATE TABLE agent_messages (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    session_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    run_id BIGINT,
    role VARCHAR(16) NOT NULL,
    content LONGTEXT,
    tool_calls_json LONGTEXT,
    attachments_json LONGTEXT,
    cards_json LONGTEXT,
    token_usage_json LONGTEXT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_agent_messages_session FOREIGN KEY (session_id) REFERENCES agent_sessions(id) ON DELETE CASCADE,
    CONSTRAINT fk_agent_messages_user FOREIGN KEY (user_id) REFERENCES users(id),
    CONSTRAINT fk_agent_messages_run FOREIGN KEY (run_id) REFERENCES agent_runs(id) ON DELETE SET NULL,
    CONSTRAINT chk_agent_messages_role CHECK (role IN ('USER','ASSISTANT','TOOL'))
);
CREATE INDEX idx_agent_messages_session ON agent_messages(session_id, id);

CREATE TABLE agent_pending_actions (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    run_id BIGINT NOT NULL,
    session_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    tool_name VARCHAR(128) NOT NULL,
    risk_level VARCHAR(24) NOT NULL,
    args_json LONGTEXT,
    preview_json LONGTEXT,
    status VARCHAR(24) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    expires_at TIMESTAMP NOT NULL,
    decided_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_agent_pending_idempotency UNIQUE (idempotency_key),
    CONSTRAINT fk_agent_pending_run FOREIGN KEY (run_id) REFERENCES agent_runs(id) ON DELETE CASCADE,
    CONSTRAINT fk_agent_pending_session FOREIGN KEY (session_id) REFERENCES agent_sessions(id) ON DELETE CASCADE,
    CONSTRAINT fk_agent_pending_user FOREIGN KEY (user_id) REFERENCES users(id),
    CONSTRAINT chk_agent_pending_status CHECK (status IN ('PENDING','APPROVED','REJECTED','EXPIRED','EXECUTED'))
);
CREATE INDEX idx_agent_pending_user_status ON agent_pending_actions(user_id, status, expires_at);

CREATE TABLE agent_attachments (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    session_id BIGINT,
    user_id BIGINT NOT NULL,
    file_name VARCHAR(255) NOT NULL,
    content_type VARCHAR(160),
    file_size BIGINT NOT NULL DEFAULT 0,
    storage_path VARCHAR(512) NOT NULL,
    parsed_meta_json LONGTEXT,
    expires_at TIMESTAMP NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_agent_attach_user FOREIGN KEY (user_id) REFERENCES users(id)
);
CREATE INDEX idx_agent_attach_user_expire ON agent_attachments(user_id, expires_at);

INSERT INTO permission_catalog(permission_code, module_code, module_name, action_code, action_name, description, sort_order)
SELECT 'agent.copilot.use', 'agent.copilot', 'AI 助手', 'use', '使用 AI 助手', '打开全局 AI 助手并进行对话、上传文件与调用本人有权限的工具', 900
FROM (SELECT 1 AS dummy) t
WHERE NOT EXISTS (SELECT 1 FROM permission_catalog WHERE permission_code = 'agent.copilot.use');

INSERT INTO role_permissions(role_id, permission)
SELECT r.id, 'agent.copilot.use'
FROM roles r
WHERE (r.id = 1 OR r.name = '管理员' OR UPPER(r.name) = 'ADMIN')
  AND NOT EXISTS (
    SELECT 1 FROM role_permissions rp WHERE rp.role_id = r.id AND rp.permission = 'agent.copilot.use'
  );
