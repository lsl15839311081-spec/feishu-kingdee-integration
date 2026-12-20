-- Synthetic mappings for integration rehearsal. They are intentionally disabled in the shared test DB.
-- Enable only within an entirely simulated run; never use these codes in a live Kingdee request.
INSERT INTO organization_mapping (mapping_type, feishu_id, kingdee_organization_code, kingdee_code, enabled)
VALUES
('ORGANIZATION','MOCK-FS-ORG-001','MOCK-KD-ORG-001','MOCK-KD-ORG-001',FALSE),
('DEPARTMENT','MOCK-FS-DEPT-001','MOCK-KD-ORG-001','MOCK-KD-DEPT-001',FALSE),
('DEPARTMENT','MOCK-FS-DEPT-002','MOCK-KD-ORG-001','MOCK-KD-DEPT-002',FALSE),
('PERSON','MOCK-FS-USER-001','MOCK-KD-ORG-001','MOCK-KD-EMP-001',FALSE),
('PERSON','MOCK-FS-USER-002','MOCK-KD-ORG-001','MOCK-KD-EMP-002',FALSE),
('PERSON','MOCK-FS-USER-003','MOCK-KD-ORG-001','MOCK-KD-EMP-003',FALSE)
ON DUPLICATE KEY UPDATE kingdee_code=VALUES(kingdee_code),enabled=FALSE;
