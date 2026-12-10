CREATE TABLE idempotency_keys (
    id BINARY(16) NOT NULL,
    idempotency_key VARCHAR(255) NOT NULL,
    scope VARCHAR(255) NOT NULL,
    status_code INT NULL,
    response_body MEDIUMTEXT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_idempotency_keys_key_scope (idempotency_key, scope)
);
