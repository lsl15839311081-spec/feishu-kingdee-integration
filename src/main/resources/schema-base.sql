-- Shared integration tables. External identifiers are stored as strings.
-- Use utf8mb4 with a case-sensitive collation in MySQL.
CREATE TABLE IF NOT EXISTS approval_record (
    instance_id VARCHAR(128) PRIMARY KEY,
    approval_code VARCHAR(128),
    business_type VARCHAR(32) NOT NULL,
    applicant_id VARCHAR(128) NOT NULL,
    approval_status VARCHAR(32) NOT NULL,
    raw_payload LONGTEXT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_approval_status (business_type, approval_status, updated_at)
);

CREATE TABLE IF NOT EXISTS document_relation (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    instance_id VARCHAR(128) NOT NULL,
    kingdee_organization_code VARCHAR(128) NOT NULL,
    kingdee_form_id VARCHAR(128) NOT NULL,
    document_no VARCHAR(128) NOT NULL,
    kingdee_document_id VARCHAR(128),
    document_status VARCHAR(32),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_relation_approval FOREIGN KEY (instance_id)
        REFERENCES approval_record (instance_id),
    CONSTRAINT uq_document_relation UNIQUE
        (instance_id, kingdee_organization_code, kingdee_form_id, document_no),
    INDEX idx_relation_document (kingdee_organization_code, kingdee_form_id, document_no)
);

CREATE TABLE IF NOT EXISTS field_mapping (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    business_type VARCHAR(32) NOT NULL,
    direction VARCHAR(24) NOT NULL,
    approval_code VARCHAR(128) NOT NULL,
    kingdee_form_id VARCHAR(128) NOT NULL,
    bill_type_code VARCHAR(64) NOT NULL DEFAULT '',
    source_path VARCHAR(128) NOT NULL,
    target_path VARCHAR(128) NOT NULL,
    transform_rule TEXT,
    required_flag BOOLEAN NOT NULL DEFAULT FALSE,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_field_mapping UNIQUE
        (business_type, direction, approval_code, kingdee_form_id, bill_type_code, source_path, target_path)
);

CREATE TABLE IF NOT EXISTS organization_mapping (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    mapping_type VARCHAR(32) NOT NULL,
    feishu_id VARCHAR(128) NOT NULL,
    kingdee_organization_code VARCHAR(128) NOT NULL,
    kingdee_code VARCHAR(128) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_organization_mapping UNIQUE
        (mapping_type, feishu_id, kingdee_organization_code),
    INDEX idx_organization_kingdee (mapping_type, kingdee_organization_code, kingdee_code)
);

-- Shared by the material reader and the Feishu Bitable writer.
CREATE TABLE IF NOT EXISTS material_mapping (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    organization_code VARCHAR(128) NOT NULL,
    material_code VARCHAR(128) NOT NULL,
    bitable_app_token VARCHAR(128) NOT NULL,
    bitable_table_id VARCHAR(128) NOT NULL,
    bitable_record_id VARCHAR(128) NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    last_synced_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_material_mapping UNIQUE
        (organization_code, material_code, bitable_app_token, bitable_table_id),
    CONSTRAINT uq_material_record UNIQUE
        (bitable_app_token, bitable_table_id, bitable_record_id)
);

CREATE TABLE IF NOT EXISTS sync_task (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_key VARCHAR(192) NOT NULL UNIQUE,
    instance_id VARCHAR(128),
    task_type VARCHAR(32) NOT NULL,
    source_system VARCHAR(32) NOT NULL,
    target_system VARCHAR(32) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    retry_count INT NOT NULL DEFAULT 0,
    next_retry_at TIMESTAMP NULL,
    request_payload LONGTEXT,
    last_error TEXT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_task_approval FOREIGN KEY (instance_id)
        REFERENCES approval_record (instance_id),
    CONSTRAINT chk_task_retry_count CHECK (retry_count >= 0),
    INDEX idx_task_schedule (status, next_retry_at),
    INDEX idx_task_instance (instance_id)
);

CREATE TABLE IF NOT EXISTS sync_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    operation VARCHAR(128) NOT NULL,
    outcome VARCHAR(32) NOT NULL,
    http_status INT,
    external_code VARCHAR(128),
    error_message TEXT,
    duration_ms BIGINT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_log_task FOREIGN KEY (task_id) REFERENCES sync_task (id),
    CONSTRAINT chk_log_attempt CHECK (attempt_no >= 1),
    CONSTRAINT chk_log_duration CHECK (duration_ms >= 0),
    INDEX idx_log_task_time (task_id, created_at),
    INDEX idx_log_outcome_time (outcome, created_at)
);

CREATE TABLE IF NOT EXISTS audit_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    actor_id VARCHAR(128) NOT NULL,
    action VARCHAR(64) NOT NULL,
    target_type VARCHAR(64) NOT NULL,
    target_id VARCHAR(192),
    outcome VARCHAR(32) NOT NULL,
    details TEXT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_audit_actor_time (actor_id, created_at),
    INDEX idx_audit_target_time (target_type, target_id, created_at)
);
CREATE TABLE IF NOT EXISTS kingdee_purchase_snapshot (
    document_id VARCHAR(128) PRIMARY KEY,
    document_no VARCHAR(128) NOT NULL,
    organization_code VARCHAR(128) NOT NULL,
    document_status VARCHAR(32),
    business_date VARCHAR(32),
    modified_time VARCHAR(64),
    raw_payload LONGTEXT NOT NULL,
    synced_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_kd_purchase_no (document_no)
);
CREATE TABLE IF NOT EXISTS kingdee_inventory_snapshot (
    direction VARCHAR(8) NOT NULL,
    document_id VARCHAR(128) NOT NULL,
    document_no VARCHAR(128) NOT NULL,
    organization_code VARCHAR(128),
    document_status VARCHAR(32),
    business_date VARCHAR(32),
    warehouse_code VARCHAR(128),
    modified_time VARCHAR(64),
    raw_payload LONGTEXT NOT NULL,
    synced_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (direction, document_id),
    INDEX idx_kd_inventory_no (direction, document_no)
);
CREATE TABLE IF NOT EXISTS purchase_approval_mapping (
    instance_id VARCHAR(128) PRIMARY KEY,
    rule_json LONGTEXT NOT NULL,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_purchase_mapping_approval FOREIGN KEY (instance_id) REFERENCES approval_record(instance_id)
);
CREATE TABLE IF NOT EXISTS integration_material_catalog (
    organization_code VARCHAR(128) NOT NULL,
    material_code VARCHAR(128) NOT NULL,
    material_name VARCHAR(255),
    unit_code VARCHAR(128),
    active BOOLEAN NOT NULL,
    synced_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (organization_code, material_code)
);

CREATE TABLE IF NOT EXISTS integration_material_inventory (
    organization_code VARCHAR(128) NOT NULL,
    warehouse_code VARCHAR(128) NOT NULL,
    material_code VARCHAR(128) NOT NULL,
    material_name VARCHAR(255),
    specification VARCHAR(255),
    unit_code VARCHAR(128) NOT NULL,
    available_quantity DECIMAL(24,6),
    query_state VARCHAR(24) NOT NULL,
    query_error VARCHAR(500),
    queried_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (organization_code, warehouse_code, material_code, unit_code)
);

CREATE TABLE IF NOT EXISTS foundation_directory (
    id INT PRIMARY KEY,
    revision BIGINT NOT NULL,
    payload LONGTEXT NOT NULL,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS invoice_registry (
    invoice_number VARCHAR(20) PRIMARY KEY,
    instance_id VARCHAR(128) NOT NULL,
    approval_code VARCHAR(128) NOT NULL,
    registered_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    status VARCHAR(32) NOT NULL
);
CREATE TABLE IF NOT EXISTS finance_push_status (
    instance_id VARCHAR(128) PRIMARY KEY,
    push_state VARCHAR(32) NOT NULL,
    document_no VARCHAR(128),
    error_type VARCHAR(255)
);

-- Upgrade existing finance push status tables created with a shorter diagnostic column.
ALTER TABLE finance_push_status MODIFY COLUMN error_type VARCHAR(255);
