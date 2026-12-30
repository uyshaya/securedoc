-- ------------------------------------------------------------
-- V14: OCSP responder certificates
-- ------------------------------------------------------------
-- Each organization's intermediate issues a short-lived OCSP responder
-- certificate whose key signs OCSP answers about the intermediate's leaves
-- (Phase 5d), so the intermediate's own key never signs them. The responder
-- looks a certificate up by its serial number, hence the index.
ALTER TABLE certificate
    MODIFY COLUMN cert_type ENUM('ROOT','INTERMEDIATE','LEAF','OCSP_RESPONDER') NOT NULL,
    ADD INDEX idx_certificate_serial_number (serial_number);
