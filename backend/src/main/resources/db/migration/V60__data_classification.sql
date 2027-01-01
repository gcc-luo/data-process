ALTER TABLE data_object_fields ADD COLUMN classification_level VARCHAR(20) NOT NULL DEFAULT 'PUBLIC';
ALTER TABLE data_object_fields ADD COLUMN masking_strategy VARCHAR(20) NOT NULL DEFAULT 'NONE';
