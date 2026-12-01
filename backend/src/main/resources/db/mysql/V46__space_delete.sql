ALTER TABLE service_spaces ADD COLUMN deleted BOOLEAN NOT NULL DEFAULT FALSE;
INSERT INTO permission_catalog(permission_code,module_code,module_name,action_code,action_name,description,sort_order)
VALUES ('service.space.delete','service.space','服务空间','delete','删除','删除已停用的服务空间',516);
INSERT INTO role_permissions(role_id,permission)
SELECT 1,'service.space.delete' WHERE EXISTS (SELECT 1 FROM roles WHERE id=1)
AND NOT EXISTS (SELECT 1 FROM role_permissions WHERE role_id=1 AND permission='service.space.delete');
