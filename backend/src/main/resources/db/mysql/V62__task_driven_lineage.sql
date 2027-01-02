DROP TABLE data_object_field_lineage;
CREATE TABLE task_field_lineage (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    task_id BIGINT NOT NULL,
    task_version INTEGER NOT NULL,
    source_source_id BIGINT NOT NULL,
    source_schema VARCHAR(255) NOT NULL DEFAULT '',
    source_table VARCHAR(255) NOT NULL,
    source_field VARCHAR(255),
    target_source_id BIGINT NOT NULL,
    target_schema VARCHAR(255) NOT NULL DEFAULT '',
    target_table VARCHAR(255) NOT NULL,
    target_field VARCHAR(255),
    transform_kind VARCHAR(24) NOT NULL,
    detail VARCHAR(1000) NOT NULL DEFAULT '',
    resolved BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_task_lineage_task ON task_field_lineage(task_id);
CREATE INDEX idx_task_lineage_source ON task_field_lineage(source_source_id, source_table);
CREATE INDEX idx_task_lineage_target ON task_field_lineage(target_source_id, target_table);
DELETE FROM role_permissions WHERE permission = 'data.lineage.manage';
DELETE FROM permission_catalog WHERE permission_code = 'data.lineage.manage';
