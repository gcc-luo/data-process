CREATE TABLE bi_dataset_groups (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    parent_id BIGINT,
    name VARCHAR(128) NOT NULL,
    node_type VARCHAR(16) NOT NULL,
    sort_order INTEGER NOT NULL DEFAULT 0,
    owner_id BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (parent_id) REFERENCES bi_dataset_groups(id),
    FOREIGN KEY (owner_id) REFERENCES users(id),
    CONSTRAINT bi_dataset_group_type CHECK (node_type IN ('FOLDER', 'DATASET'))
);

CREATE INDEX idx_bi_dataset_groups_parent ON bi_dataset_groups(parent_id, sort_order);

CREATE TABLE bi_datasets (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    group_id BIGINT NOT NULL UNIQUE,
    name VARCHAR(160) NOT NULL,
    description VARCHAR(1000) NOT NULL DEFAULT '',
    mode VARCHAR(24) NOT NULL,
    union_json LONGTEXT NOT NULL,
    sql_params_json LONGTEXT NOT NULL,
    created_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (group_id) REFERENCES bi_dataset_groups(id) ON DELETE CASCADE,
    FOREIGN KEY (created_by) REFERENCES users(id),
    CONSTRAINT bi_dataset_mode CHECK (mode IN ('SINGLE_SOURCE', 'FEDERATED'))
);

CREATE TABLE bi_dataset_tables (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    dataset_id BIGINT NOT NULL,
    node_key VARCHAR(64) NOT NULL,
    source_id BIGINT NOT NULL,
    table_type VARCHAR(16) NOT NULL,
    catalog_name VARCHAR(255),
    schema_name VARCHAR(255),
    table_name VARCHAR(255),
    sql_text LONGTEXT,
    alias VARCHAR(64) NOT NULL,
    UNIQUE (dataset_id, node_key),
    FOREIGN KEY (dataset_id) REFERENCES bi_datasets(id) ON DELETE CASCADE,
    FOREIGN KEY (source_id) REFERENCES data_sources(id),
    CONSTRAINT bi_dataset_table_type CHECK (table_type IN ('DB', 'SQL'))
);

CREATE INDEX idx_bi_dataset_tables_source ON bi_dataset_tables(source_id);

CREATE TABLE bi_dataset_fields (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    dataset_id BIGINT NOT NULL,
    table_node_key VARCHAR(64),
    origin_name VARCHAR(255) NOT NULL,
    display_name VARCHAR(255) NOT NULL,
    data_type VARCHAR(16) NOT NULL,
    field_group VARCHAR(16) NOT NULL,
    is_calculated BOOLEAN NOT NULL DEFAULT FALSE,
    expression LONGTEXT,
    checked BOOLEAN NOT NULL DEFAULT TRUE,
    sort_order INTEGER NOT NULL DEFAULT 0,
    FOREIGN KEY (dataset_id) REFERENCES bi_datasets(id) ON DELETE CASCADE,
    CONSTRAINT bi_dataset_field_type CHECK (data_type IN ('TEXT', 'NUMBER', 'TIME', 'BOOLEAN')),
    CONSTRAINT bi_dataset_field_group CHECK (field_group IN ('DIMENSION', 'MEASURE'))
);

CREATE INDEX idx_bi_dataset_fields_dataset ON bi_dataset_fields(dataset_id, sort_order);

INSERT INTO permission_catalog(permission_code,module_code,module_name,action_code,action_name,description,sort_order) VALUES
('bi.dataset.read','bi.dataset','BI数据集','read','查看','读取数据集目录树、数据集定义与数据源列表',601),
('bi.dataset.create','bi.dataset','BI数据集','create','新增','创建数据集目录与数据集',602),
('bi.dataset.update','bi.dataset','BI数据集','update','修改','修改数据集目录、定义与字段配置',603),
('bi.dataset.delete','bi.dataset','BI数据集','delete','删除','删除数据集目录与数据集',604),
('bi.dataset.preview','bi.dataset','BI数据集','preview','预览','预览数据集、解析SQL列及校验计算字段',605);

INSERT INTO role_permissions(role_id,permission)
SELECT 1,pc.permission_code
FROM permission_catalog pc
WHERE pc.module_code = 'bi.dataset'
  AND EXISTS (SELECT 1 FROM roles WHERE id=1)
  AND NOT EXISTS (SELECT 1 FROM role_permissions rp WHERE rp.role_id=1 AND rp.permission=pc.permission_code);

INSERT INTO menus(id,parent_id,name,menu_type,route_path,component,permission,icon,sort_order,visible,enabled)
SELECT next_id,NULL,'BI报表','D','/bi','bi','','bi',55,TRUE,TRUE
FROM (SELECT COALESCE(MAX(id),0)+1 AS next_id FROM menus) menu_ids
WHERE NOT EXISTS (SELECT 1 FROM menus WHERE component='bi' AND parent_id IS NULL);

INSERT INTO menus(id,parent_id,name,menu_type,route_path,component,permission,icon,sort_order,visible,enabled)
SELECT next_id,parent_menu.pid,'数据集','M','/bi/datasets','bi/datasets','','biDataset',10,TRUE,TRUE
FROM (SELECT COALESCE(MAX(id),0)+1 AS next_id FROM menus) menu_ids
JOIN (SELECT MIN(id) AS pid FROM menus WHERE component='bi' AND parent_id IS NULL) parent_menu ON parent_menu.pid IS NOT NULL
WHERE NOT EXISTS (SELECT 1 FROM menus WHERE component='bi/datasets');

INSERT INTO role_menus(role_id,menu_id)
SELECT r.id,m.id
FROM roles r
JOIN menus m ON m.component IN ('bi','bi/datasets')
WHERE r.id=1
  AND NOT EXISTS (SELECT 1 FROM role_menus rm WHERE rm.role_id=r.id AND rm.menu_id=m.id);
