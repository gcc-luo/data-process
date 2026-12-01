DROP TABLE service_source_credentials;
DELETE FROM role_permissions WHERE permission = 'service.credential.manage';
DELETE FROM permission_catalog WHERE module_code = 'service.credential';
