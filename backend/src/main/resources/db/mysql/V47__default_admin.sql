-- 项目硬性要求：本地/开发环境初始化后内置 admin/admin。
-- 仅在 MySQL 迁移集提供；H2 测试继续由测试用例自行创建账号。
INSERT INTO departments (id, name) VALUES (1, '默认部门')
ON DUPLICATE KEY UPDATE name = VALUES(name);

INSERT INTO roles (id, name, role_key, sort_order, enabled) VALUES (1, '平台管理员', 'platform_admin', 0, TRUE)
ON DUPLICATE KEY UPDATE name = VALUES(name), role_key = VALUES(role_key), enabled = TRUE;

INSERT INTO users (id, username, password_hash, department_id, enabled, deleted, security_version, nickname)
VALUES (1, 'admin', '$2y$10$6uuXeRb/YsRahaeVxw9wQuNRcNaFxKbnT/grBeqg0Rwru9woh0uja', 1, TRUE, FALSE, UUID(), 'admin')
ON DUPLICATE KEY UPDATE
    username = 'admin',
    password_hash = VALUES(password_hash),
    department_id = 1,
    enabled = TRUE,
    deleted = FALSE,
    nickname = 'admin';

INSERT IGNORE INTO user_roles (user_id, role_id)
SELECT id, 1 FROM users WHERE username = 'admin';

INSERT IGNORE INTO role_permissions (role_id, permission)
SELECT 1, permission_code FROM permission_catalog;
