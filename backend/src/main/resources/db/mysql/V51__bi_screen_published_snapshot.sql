ALTER TABLE bi_screens ADD COLUMN published_name VARCHAR(160);
ALTER TABLE bi_screens ADD COLUMN published_description VARCHAR(1000);
ALTER TABLE bi_screens ADD COLUMN published_config_json LONGTEXT;
ALTER TABLE bi_screens ADD COLUMN published_pages_json LONGTEXT;

UPDATE bi_screens
SET published_name=name, published_description=description,
    published_config_json=config_json, published_pages_json=pages_json
WHERE status='PUBLISHED';
