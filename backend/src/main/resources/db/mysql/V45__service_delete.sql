ALTER TABLE object_services ADD COLUMN deleted BOOLEAN NOT NULL DEFAULT FALSE;
INSERT INTO permission_catalog(permission_code,module_code,module_name,action_code,action_name,description,sort_order)
VALUES ('service.definition.delete','service.definition','服务管理','delete','删除','删除草稿或已下线服务',515);
INSERT INTO role_permissions(role_id,permission)
SELECT 1,'service.definition.delete' WHERE EXISTS (SELECT 1 FROM roles WHERE id=1)
AND NOT EXISTS (SELECT 1 FROM role_permissions WHERE role_id=1 AND permission='service.definition.delete');
