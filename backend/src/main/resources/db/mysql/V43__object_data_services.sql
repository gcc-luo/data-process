DROP TABLE service_invocations;
DROP TABLE service_grants;
DROP TABLE service_callers;
DROP TABLE data_services;

CREATE TABLE service_source_credentials (
    source_id BIGINT PRIMARY KEY REFERENCES data_sources(id),
    username VARCHAR(128) NOT NULL, password_cipher LONGTEXT NOT NULL,
    revision BIGINT NOT NULL DEFAULT 1, attested_revision BIGINT, attested_definition_hash CHAR(64),
    attested_by BIGINT REFERENCES users(id), attested_at TIMESTAMP NULL,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE object_services (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(160) NOT NULL, description VARCHAR(1000) NOT NULL DEFAULT '',
    owner_id BIGINT NOT NULL REFERENCES users(id), draft_json LONGTEXT NOT NULL,
    draft_revision BIGINT NOT NULL DEFAULT 1, published_version BIGINT,
    state VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT object_service_state CHECK (state IN ('DRAFT','PUBLISHED','OFFLINE'))
);
CREATE TABLE object_service_versions (
    service_id BIGINT NOT NULL REFERENCES object_services(id), version BIGINT NOT NULL,
    method VARCHAR(4) NOT NULL, path VARCHAR(180) NOT NULL, definition_json LONGTEXT NOT NULL,
    credential_revision BIGINT NOT NULL, created_by BIGINT NOT NULL REFERENCES users(id),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY(service_id,version), CONSTRAINT object_service_method CHECK (method IN ('GET','POST'))
);
CREATE TABLE object_service_routes (
    method VARCHAR(4) NOT NULL, path VARCHAR(180) NOT NULL,
    service_id BIGINT NOT NULL UNIQUE, version BIGINT NOT NULL,
    PRIMARY KEY(path),
    FOREIGN KEY(service_id,version) REFERENCES object_service_versions(service_id,version)
);
CREATE TABLE object_service_refs (
    service_id BIGINT NOT NULL, version BIGINT NOT NULL,
    object_id BIGINT NOT NULL REFERENCES data_objects(id),
    source_id BIGINT NOT NULL REFERENCES data_sources(id),
    identity_hash CHAR(64) NOT NULL, object_version BIGINT NOT NULL, metadata_hash CHAR(64) NOT NULL,
    PRIMARY KEY(service_id,version,object_id),
    FOREIGN KEY(service_id,version) REFERENCES object_service_versions(service_id,version)
);
CREATE TABLE object_service_draft_refs (
    service_id BIGINT NOT NULL REFERENCES object_services(id),
    object_id BIGINT NOT NULL REFERENCES data_objects(id),
    source_id BIGINT NOT NULL REFERENCES data_sources(id),
    identity_hash CHAR(64) NOT NULL, object_version BIGINT NOT NULL, metadata_hash CHAR(64) NOT NULL,
    PRIMARY KEY(service_id,object_id)
);
CREATE TABLE service_spaces (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(160) NOT NULL UNIQUE, contact_name VARCHAR(128) NOT NULL DEFAULT '',
    contact_info VARCHAR(255) NOT NULL DEFAULT '', enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE service_space_keys (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    space_id BIGINT NOT NULL REFERENCES service_spaces(id), name VARCHAR(160) NOT NULL,
    token_hash CHAR(64) NOT NULL UNIQUE, enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, disabled_at TIMESTAMP NULL
);
CREATE TABLE service_space_grants (
    space_id BIGINT NOT NULL REFERENCES service_spaces(id),
    service_id BIGINT NOT NULL REFERENCES object_services(id), limit_per_minute INTEGER NOT NULL,
    PRIMARY KEY(space_id,service_id),
    CONSTRAINT service_grant_limit CHECK (limit_per_minute BETWEEN 1 AND 10000)
);
CREATE TABLE service_space_quota_windows (
    space_id BIGINT NOT NULL, service_id BIGINT NOT NULL, minute_epoch BIGINT NOT NULL,
    used INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(space_id,service_id,minute_epoch),
    CONSTRAINT service_quota_used CHECK (used >= 0)
);
CREATE TABLE object_service_invocations (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    service_id BIGINT NOT NULL, version BIGINT NOT NULL,
    space_id BIGINT NOT NULL REFERENCES service_spaces(id),
    key_id BIGINT NOT NULL REFERENCES service_space_keys(id), request_id VARCHAR(36) NOT NULL UNIQUE,
    started_at TIMESTAMP NOT NULL, duration_ms BIGINT, outcome VARCHAR(16) NOT NULL,
    FOREIGN KEY(service_id,version) REFERENCES object_service_versions(service_id,version),
    CONSTRAINT service_invocation_outcome CHECK (outcome IN ('PENDING','SUCCESS','FAILED'))
);

DELETE FROM role_permissions WHERE permission LIKE 'service.service.%' OR permission LIKE 'service.caller.%';
DELETE FROM permission_catalog WHERE module_code IN ('service.service', 'service.caller');

INSERT INTO permission_catalog(permission_code,module_code,module_name,action_code,action_name,description,sort_order) VALUES
('service.definition.read','service.definition','服务管理','read','查看','读取数据服务列表与定义',501),
('service.definition.create','service.definition','服务管理','create','新增','创建数据服务草稿',502),
('service.definition.update','service.definition','服务管理','update','修改','修改数据服务草稿',503),
('service.definition.debug','service.definition','服务管理','debug','调试','在线调试服务草稿',504),
('service.definition.publish','service.definition','服务管理','publish','发布','发布数据服务不可变版本',505),
('service.definition.offline','service.definition','服务管理','offline','下线','下线已发布数据服务',506),
('service.space.read','service.space','服务空间','read','查看','读取服务空间、密钥列表与授权',507),
('service.space.create','service.space','服务空间','create','新增','创建企业服务空间',508),
('service.space.update','service.space','服务空间','update','修改','修改服务空间联系信息',509),
('service.space.disable','service.space','服务空间','disable','停用','停用服务空间',510),
('service.space.manage_key','service.space','服务空间','manage_key','密钥管理','创建与停用空间访问密钥',511),
('service.space.manage_grant','service.space','服务空间','manage_grant','服务授权','授权或撤销空间对服务的访问与限流',512),
('service.space.read_usage','service.space','服务空间','read_usage','调用统计','查看空间调用统计',513),
('service.credential.manage','service.credential','服务只读凭据','manage','管理凭据','配置与核验数据服务只读数据库凭据',514);

INSERT INTO role_permissions(role_id,permission)
SELECT 1,pc.permission_code
FROM permission_catalog pc
WHERE pc.module_code IN ('service.definition','service.space','service.credential')
  AND EXISTS (SELECT 1 FROM roles WHERE id=1)
  AND NOT EXISTS (SELECT 1 FROM role_permissions rp WHERE rp.role_id=1 AND rp.permission=pc.permission_code);

UPDATE menus
SET name='数据服务',menu_type='D',route_path='/services',permission='',icon='service',visible=TRUE,enabled=TRUE
WHERE component='services' AND parent_id IS NULL;

INSERT INTO menus(id,parent_id,name,menu_type,route_path,component,permission,icon,sort_order,visible,enabled)
SELECT next_id,NULL,'数据服务','D','/services','services','','service',50,TRUE,TRUE
FROM (SELECT COALESCE(MAX(id),0)+1 AS next_id FROM menus) menu_ids
WHERE NOT EXISTS (SELECT 1 FROM menus WHERE component='services' AND parent_id IS NULL);

INSERT INTO menus(id,parent_id,name,menu_type,route_path,component,permission,icon,sort_order,visible,enabled)
SELECT next_id,parent_menu.pid,'服务管理','M','/services/manage','services/manage','','service',10,TRUE,TRUE
FROM (SELECT COALESCE(MAX(id),0)+1 AS next_id FROM menus) menu_ids
JOIN (SELECT MIN(id) AS pid FROM menus WHERE component='services' AND parent_id IS NULL) parent_menu ON parent_menu.pid IS NOT NULL
WHERE NOT EXISTS (SELECT 1 FROM menus WHERE component='services/manage');

INSERT INTO menus(id,parent_id,name,menu_type,route_path,component,permission,icon,sort_order,visible,enabled)
SELECT next_id,parent_menu.pid,'服务空间','M','/services/spaces','services/spaces','','key',20,TRUE,TRUE
FROM (SELECT COALESCE(MAX(id),0)+1 AS next_id FROM menus) menu_ids
JOIN (SELECT MIN(id) AS pid FROM menus WHERE component='services' AND parent_id IS NULL) parent_menu ON parent_menu.pid IS NOT NULL
WHERE NOT EXISTS (SELECT 1 FROM menus WHERE component='services/spaces');

INSERT INTO role_menus(role_id,menu_id)
SELECT r.id,m.id
FROM roles r
JOIN menus m ON m.component IN ('services','services/manage','services/spaces')
WHERE r.id=1
  AND NOT EXISTS (SELECT 1 FROM role_menus rm WHERE rm.role_id=r.id AND rm.menu_id=m.id);
