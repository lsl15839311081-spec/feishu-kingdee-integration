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
