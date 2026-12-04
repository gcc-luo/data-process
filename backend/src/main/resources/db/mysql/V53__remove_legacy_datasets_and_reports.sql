DELETE FROM role_menus WHERE menu_id IN (SELECT id FROM menus WHERE component = 'assets/datasets');
DELETE FROM menus WHERE component = 'assets/datasets';

DELETE FROM role_permissions
WHERE permission LIKE 'datasource.dataset.%'
   OR permission LIKE 'datasource.query.%'
   OR permission LIKE 'report.report.%'
   OR permission LIKE 'report.dashboard.%';

DELETE FROM permission_catalog
WHERE module_code IN ('datasource.dataset', 'datasource.query', 'report.report', 'report.dashboard');

SET @fk_name = (
    SELECT CONSTRAINT_NAME
    FROM information_schema.KEY_COLUMN_USAGE
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'data_objects'
      AND COLUMN_NAME = 'dataset_id'
      AND REFERENCED_TABLE_NAME = 'datasets'
    LIMIT 1
);
SET @drop_fk_sql = IF(
    @fk_name IS NOT NULL,
    CONCAT('ALTER TABLE data_objects DROP FOREIGN KEY `', REPLACE(@fk_name, '`', '``'), '`'),
    'SELECT 1'
);
PREPARE drop_fk_stmt FROM @drop_fk_sql;
EXECUTE drop_fk_stmt;
DEALLOCATE PREPARE drop_fk_stmt;
ALTER TABLE data_objects DROP COLUMN dataset_id;

DROP TABLE IF EXISTS dashboard_reports;
DROP TABLE IF EXISTS dashboards;
DROP TABLE IF EXISTS reports;
DROP TABLE IF EXISTS dataset_role_fields;
DROP TABLE IF EXISTS dataset_role_rules;
DROP TABLE IF EXISTS dataset_fields;
DROP TABLE IF EXISTS datasets;
