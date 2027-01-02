-- Lineage graph lookups always carry schema (same source/table in different schemas must not mix),
-- so the runtime queries need indexes that include the schema column added by V62.
CREATE INDEX idx_task_lineage_src_schema ON task_field_lineage(source_source_id, source_schema, source_table);
CREATE INDEX idx_task_lineage_dst_schema ON task_field_lineage(target_source_id, target_schema, target_table);

INSERT INTO permission_catalog(permission_code,module_code,module_name,action_code,action_name,description,sort_order)
VALUES ('data.lineage.read','data.lineage','数据血缘','read','查看','查看数据对象与任务的字段级血缘',519);

INSERT INTO role_permissions(role_id,permission)
SELECT 1,'data.lineage.read' WHERE EXISTS (SELECT 1 FROM roles WHERE id=1)
AND NOT EXISTS (SELECT 1 FROM role_permissions WHERE role_id=1 AND permission='data.lineage.read');

INSERT INTO menus(id,parent_id,name,menu_type,route_path,component,permission,icon,sort_order,visible,enabled)
SELECT COALESCE(MAX(id),0)+1,2,'数据血缘','M','/assets/lineage','assets/lineage','','lineage',55,TRUE,TRUE FROM menus
WHERE NOT EXISTS (SELECT 1 FROM menus WHERE component='assets/lineage');

INSERT INTO role_menus(role_id,menu_id)
SELECT 1,m.id FROM menus m
WHERE m.component='assets/lineage'
  AND EXISTS (SELECT 1 FROM roles WHERE id=1)
  AND NOT EXISTS (SELECT 1 FROM role_menus rm WHERE rm.role_id=1 AND rm.menu_id=m.id);
