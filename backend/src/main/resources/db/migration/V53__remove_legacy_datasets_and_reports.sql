DELETE FROM role_menus WHERE menu_id IN (SELECT id FROM menus WHERE component = 'assets/datasets');
DELETE FROM menus WHERE component = 'assets/datasets';

DELETE FROM role_permissions
WHERE permission LIKE 'datasource.dataset.%'
   OR permission LIKE 'datasource.query.%'
   OR permission LIKE 'report.report.%'
   OR permission LIKE 'report.dashboard.%';

DELETE FROM permission_catalog
WHERE module_code IN ('datasource.dataset', 'datasource.query', 'report.report', 'report.dashboard');

ALTER TABLE data_objects DROP COLUMN dataset_id;

DROP TABLE dashboard_reports;
DROP TABLE dashboards;
DROP TABLE reports;
DROP TABLE dataset_role_fields;
DROP TABLE dataset_role_rules;
DROP TABLE dataset_fields;
DROP TABLE datasets;
