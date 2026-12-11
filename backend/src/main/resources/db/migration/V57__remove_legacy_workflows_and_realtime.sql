DELETE FROM role_menus WHERE menu_id IN (SELECT id FROM menus WHERE component IN ('tasks', 'realtime'));
DELETE FROM menus WHERE component IN ('tasks', 'realtime');

DELETE FROM role_permissions
WHERE permission LIKE 'workflow.workflow.%'
   OR permission LIKE 'workflow.schedule.%'
   OR permission LIKE 'workflow.realtime.%';

DELETE FROM permission_catalog
WHERE module_code IN ('workflow.workflow', 'workflow.schedule', 'workflow.realtime');

DELETE FROM execution_logs WHERE owner_type = 'WORKFLOW_NODE';

DROP TABLE IF EXISTS realtime_jobs;
DROP TABLE IF EXISTS workflow_node_attempts;
DROP TABLE IF EXISTS workflow_run_nodes;
DROP TABLE IF EXISTS workflow_runs;
DROP TABLE IF EXISTS workflow_schedules;
DROP TABLE IF EXISTS workflow_edges;
DROP TABLE IF EXISTS workflow_nodes;
DROP TABLE IF EXISTS workflow_versions;
DROP TABLE IF EXISTS workflow_definitions;
