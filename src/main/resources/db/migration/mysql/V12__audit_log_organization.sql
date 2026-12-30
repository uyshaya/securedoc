-- ------------------------------------------------------------
-- V12: audit_log rows name their organization and carry details
-- ------------------------------------------------------------
-- The first rows written are certificate revocations (Phase 5a), listed per
-- organization on the owner's Certificates page, so each row names its
-- organization. No foreign key: SYSTEM rows may belong to none, and the
-- audit trail must outlive what it describes. details holds the reason and
-- the owner's note (up to 300 characters) in plain text.
ALTER TABLE audit_log
    ADD COLUMN organization_id CHAR(36) NULL AFTER actor_role,
    ADD COLUMN details VARCHAR(500) NULL AFTER ip_address,
    ADD INDEX idx_audit_log_organization_created (organization_id, created_at);
