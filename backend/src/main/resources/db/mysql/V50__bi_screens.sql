CREATE TABLE bi_screen_groups (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    parent_id BIGINT,
    name VARCHAR(128) NOT NULL,
    node_type VARCHAR(16) NOT NULL,
    sort_order INTEGER NOT NULL DEFAULT 0,
    owner_id BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (parent_id) REFERENCES bi_screen_groups(id),
    FOREIGN KEY (owner_id) REFERENCES users(id),
    CONSTRAINT bi_screen_group_type CHECK (node_type IN ('FOLDER', 'SCREEN'))
);

CREATE INDEX idx_bi_screen_groups_parent ON bi_screen_groups(parent_id, sort_order);

CREATE TABLE bi_screens (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    group_id BIGINT NOT NULL UNIQUE,
    name VARCHAR(160) NOT NULL,
    description VARCHAR(1000) NOT NULL DEFAULT '',
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    config_json LONGTEXT NOT NULL,
    pages_json LONGTEXT NOT NULL,
    created_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (group_id) REFERENCES bi_screen_groups(id) ON DELETE CASCADE,
    FOREIGN KEY (created_by) REFERENCES users(id),
    CONSTRAINT bi_screen_status CHECK (status IN ('DRAFT', 'PUBLISHED'))
);

CREATE TABLE bi_screen_datasets (
    screen_id BIGINT NOT NULL,
    dataset_id BIGINT NOT NULL,
    PRIMARY KEY (screen_id, dataset_id),
    FOREIGN KEY (screen_id) REFERENCES bi_screens(id) ON DELETE CASCADE,
    FOREIGN KEY (dataset_id) REFERENCES bi_datasets(id)
);

CREATE INDEX idx_bi_screen_datasets_dataset ON bi_screen_datasets(dataset_id);
INSERT INTO permission_catalog(permission_code,module_code,module_name,action_code,action_name,description,sort_order) VALUES
('bi.screen.read','bi.screen','BI数据大屏','read','查看','读取大屏目录与定义',611),
('bi.screen.create','bi.screen','BI数据大屏','create','新增','创建大屏目录与大屏',612),
('bi.screen.update','bi.screen','BI数据大屏','update','修改','编辑大屏页面、组件与图表配置',613),
('bi.screen.delete','bi.screen','BI数据大屏','delete','删除','删除大屏目录与大屏',614),
('bi.screen.publish','bi.screen','BI数据大屏','publish','发布','发布或撤回大屏',615);

INSERT INTO role_permissions(role_id,permission)
SELECT 1,pc.permission_code
FROM permission_catalog pc
WHERE pc.module_code = 'bi.screen'
  AND EXISTS (SELECT 1 FROM roles WHERE id=1)
  AND NOT EXISTS (SELECT 1 FROM role_permissions rp WHERE rp.role_id=1 AND rp.permission=pc.permission_code);

INSERT INTO menus(id,parent_id,name,menu_type,route_path,component,permission,icon,sort_order,visible,enabled)
SELECT next_id,parent_menu.pid,'数据大屏','M','/bi/screens','bi/screens','','biScreen',6,TRUE,TRUE
FROM (SELECT COALESCE(MAX(id),0)+1 AS next_id FROM menus) menu_ids
JOIN (SELECT MIN(id) AS pid FROM menus WHERE component='bi' AND parent_id IS NULL) parent_menu ON parent_menu.pid IS NOT NULL
WHERE NOT EXISTS (SELECT 1 FROM menus WHERE component='bi/screens');

INSERT INTO role_menus(role_id,menu_id)
SELECT r.id,m.id
FROM roles r
JOIN menus m ON m.component IN ('bi','bi/screens')
WHERE r.id=1
  AND NOT EXISTS (SELECT 1 FROM role_menus rm WHERE rm.role_id=r.id AND rm.menu_id=m.id);