ALTER TABLE askdata_models DROP CONSTRAINT chk_askdata_model_type;
ALTER TABLE askdata_models ADD CONSTRAINT chk_askdata_model_type CHECK (model_type IN ('CHAT', 'VISION', 'EMBEDDING', 'RERANK'));
