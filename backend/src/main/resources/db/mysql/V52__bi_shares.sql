CREATE TABLE bi_shares (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    token VARCHAR(64) NOT NULL UNIQUE,
    resource_type VARCHAR(16) NOT NULL,
    resource_id BIGINT NOT NULL,
    password_hash VARCHAR(120),
    expires_at TIMESTAMP NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (created_by) REFERENCES users(id),
    CONSTRAINT bi_share_resource_type CHECK (resource_type IN ('SCREEN', 'DASHBOARD')),
    CONSTRAINT bi_share_resource_unique UNIQUE (resource_type, resource_id)
);

CREATE INDEX idx_bi_shares_token ON bi_shares(token);
