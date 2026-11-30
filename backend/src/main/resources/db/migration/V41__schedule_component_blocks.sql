ALTER TABLE task_schedules ADD COLUMN blocked_reason VARCHAR(1000);
ALTER TABLE workflow_schedules ADD COLUMN blocked_reason VARCHAR(1000);
