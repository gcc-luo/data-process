CREATE TABLE data_object_field_lineage (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    source_object_id BIGINT NOT NULL,
    source_field_name VARCHAR(255) NOT NULL,
    target_object_id BIGINT NOT NULL,
    target_field_name VARCHAR(255) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_field_lineage_edge UNIQUE (source_object_id, source_field_name, target_object_id, target_field_name)
);
CREATE INDEX idx_field_lineage_target ON data_object_field_lineage(target_object_id, target_field_name);
CREATE INDEX idx_field_lineage_source ON data_object_field_lineage(source_object_id, source_field_name);
INSERT INTO permission_catalog(permission_code,module_code,module_name,action_code,action_name,description,sort_order)
VALUES ('data.lineage.manage','data.lineage','数据血缘','manage','管理','配置字段级血缘关系',519);
INSERT INTO role_permissions(role_id,permission)
SELECT 1,'data.lineage.manage' WHERE EXISTS (SELECT 1 FROM roles WHERE id=1)
AND NOT EXISTS (SELECT 1 FROM role_permissions WHERE role_id=1 AND permission='data.lineage.manage');
