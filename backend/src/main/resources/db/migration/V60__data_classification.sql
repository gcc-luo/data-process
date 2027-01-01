ALTER TABLE data_object_fields ADD COLUMN classification_level VARCHAR(20) NOT NULL DEFAULT 'PUBLIC';
ALTER TABLE data_object_fields ADD COLUMN masking_strategy VARCHAR(20) NOT NULL DEFAULT 'NONE';
INSERT INTO permission_catalog(permission_code,module_code,module_name,action_code,action_name,description,sort_order)
VALUES ('data.classification.manage','data.classification','数据分级','manage','管理','配置字段敏感级别与脱敏策略',517),
('data.mask.view_plaintext','data.mask','数据脱敏','view_plaintext','查看明文','查看敏感字段明文',518);
INSERT INTO role_permissions(role_id,permission)
SELECT 1,'data.classification.manage' WHERE EXISTS (SELECT 1 FROM roles WHERE id=1)
AND NOT EXISTS (SELECT 1 FROM role_permissions WHERE role_id=1 AND permission='data.classification.manage');
INSERT INTO role_permissions(role_id,permission)
SELECT 1,'data.mask.view_plaintext' WHERE EXISTS (SELECT 1 FROM roles WHERE id=1)
AND NOT EXISTS (SELECT 1 FROM role_permissions WHERE role_id=1 AND permission='data.mask.view_plaintext');
