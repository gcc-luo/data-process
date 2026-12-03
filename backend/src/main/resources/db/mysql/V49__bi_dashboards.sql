CREATE TABLE bi_dashboard_groups (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    parent_id BIGINT,
    name VARCHAR(128) NOT NULL,
    node_type VARCHAR(16) NOT NULL,
    sort_order INTEGER NOT NULL DEFAULT 0,
    owner_id BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (parent_id) REFERENCES bi_dashboard_groups(id),
    FOREIGN KEY (owner_id) REFERENCES users(id),
    CONSTRAINT bi_dashboard_group_type CHECK (node_type IN ('FOLDER', 'DASHBOARD'))
);

CREATE INDEX idx_bi_dashboard_groups_parent ON bi_dashboard_groups(parent_id, sort_order);

CREATE TABLE bi_dashboards (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    group_id BIGINT NOT NULL UNIQUE,
    name VARCHAR(160) NOT NULL,
    description VARCHAR(1000) NOT NULL DEFAULT '',
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    canvas_style_json LONGTEXT NOT NULL,
    layout_json LONGTEXT NOT NULL,
    created_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (group_id) REFERENCES bi_dashboard_groups(id) ON DELETE CASCADE,
    FOREIGN KEY (created_by) REFERENCES users(id),
    CONSTRAINT bi_dashboard_status CHECK (status IN ('DRAFT', 'PUBLISHED'))
);

CREATE TABLE bi_charts (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    dashboard_id BIGINT NOT NULL,
    dataset_id BIGINT NOT NULL,
    name VARCHAR(160) NOT NULL,
    chart_type VARCHAR(32) NOT NULL,
    query_config_json LONGTEXT NOT NULL,
    style_config_json LONGTEXT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (dashboard_id) REFERENCES bi_dashboards(id) ON DELETE CASCADE,
    FOREIGN KEY (dataset_id) REFERENCES bi_datasets(id)
);

CREATE INDEX idx_bi_charts_dashboard ON bi_charts(dashboard_id);
CREATE INDEX idx_bi_charts_dataset ON bi_charts(dataset_id);

INSERT INTO permission_catalog(permission_code,module_code,module_name,action_code,action_name,description,sort_order) VALUES
('bi.dashboard.read','bi.dashboard','BI仪表板','read','查看','读取仪表板目录、定义与图表数据',606),
('bi.dashboard.create','bi.dashboard','BI仪表板','create','新增','创建仪表板目录与仪表板',607),
('bi.dashboard.update','bi.dashboard','BI仪表板','update','修改','编辑仪表板布局与图表配置',608),
('bi.dashboard.delete','bi.dashboard','BI仪表板','delete','删除','删除仪表板目录与仪表板',609),
('bi.dashboard.publish','bi.dashboard','BI仪表板','publish','发布','发布或撤回仪表板',610);

INSERT INTO role_permissions(role_id,permission)
SELECT 1,pc.permission_code
FROM permission_catalog pc
WHERE pc.module_code = 'bi.dashboard'
  AND EXISTS (SELECT 1 FROM roles WHERE id=1)
  AND NOT EXISTS (SELECT 1 FROM role_permissions rp WHERE rp.role_id=1 AND rp.permission=pc.permission_code);

INSERT INTO menus(id,parent_id,name,menu_type,route_path,component,permission,icon,sort_order,visible,enabled)
SELECT next_id,parent_menu.pid,'仪表板','M','/bi/dashboards','bi/dashboards','','biDashboard',5,TRUE,TRUE
FROM (SELECT COALESCE(MAX(id),0)+1 AS next_id FROM menus) menu_ids
JOIN (SELECT MIN(id) AS pid FROM menus WHERE component='bi' AND parent_id IS NULL) parent_menu ON parent_menu.pid IS NOT NULL
WHERE NOT EXISTS (SELECT 1 FROM menus WHERE component='bi/dashboards');

INSERT INTO role_menus(role_id,menu_id)
SELECT r.id,m.id
FROM roles r
JOIN menus m ON m.component IN ('bi','bi/dashboards')
WHERE r.id=1
  AND NOT EXISTS (SELECT 1 FROM role_menus rm WHERE rm.role_id=r.id AND rm.menu_id=m.id);
