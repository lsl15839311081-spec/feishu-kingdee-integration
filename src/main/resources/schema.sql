CREATE TABLE IF NOT EXISTS mock_approval (
 instance_id VARCHAR(128) PRIMARY KEY, payload TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS mock_document (
 document_no VARCHAR(64) PRIMARY KEY, external_ref VARCHAR(128) UNIQUE, payload TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS sync_record (
 instance_id VARCHAR(128) PRIMARY KEY, business_type VARCHAR(32) NOT NULL,
 approval_status VARCHAR(32) NOT NULL, sync_status VARCHAR(32) NOT NULL, document_no VARCHAR(64)
);
CREATE TABLE IF NOT EXISTS finance_invoice (
 invoice_number VARCHAR(20) PRIMARY KEY, instance_id VARCHAR(128) NOT NULL
);
-- Mock available stock only. No real ERP balances are written here.
CREATE TABLE IF NOT EXISTS mock_available_stock (
 organization_code VARCHAR(128) NOT NULL, warehouse_code VARCHAR(128) NOT NULL,
 material_code VARCHAR(128) NOT NULL, available_quantity DECIMAL(24,6) NOT NULL,
 PRIMARY KEY (organization_code,warehouse_code,material_code),
 CHECK (available_quantity >= 0)
);
CREATE TABLE IF NOT EXISTS mock_stock_movement (
 instance_id VARCHAR(128) PRIMARY KEY, document_no VARCHAR(64) NOT NULL,
 request_key TEXT NOT NULL, status VARCHAR(16) NOT NULL, payload TEXT,
 created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
INSERT IGNORE INTO mock_available_stock VALUES ('TEST_ORG','MAIN','MAT001',20),('TEST_ORG','MAIN','MAT002',20);
