-- ------------------------------------------------------------
-- V10__pki_certificates.sql
--
-- Schema for document signing (the pki module):
--
-- org_certificate is renamed certificate, since it also holds the platform's
-- root, which belongs to no organization. It holds every certificate of the
-- chain: the SecureDoc
-- ROOT (the platform's single trust anchor, organization_id NULL), one
-- INTERMEDIATE per organization signed by that root, and one LEAF per
-- signed document. It gains the tier, the subject, a link to the issuing
-- certificate, the start of validity and the revocation state. Private
-- keys never go in this table.
--
-- Private keys are kept by envelope encryption, in two new tables:
--
-- symmetric_key holds AES-256 keys, one per stored private key, each
-- encrypted with the master key the server gets from its environment (a
-- secret store in production).
--
-- asymmetric_key holds the private key of each CA certificate (the root and
-- the intermediates), encrypted with its own symmetric key; no two private
-- keys share one, even within an organization. Leaves have no row: their
-- private keys are never stored.
--
-- The pki module owns certificate and is meant to move into its own
-- service later, so the foreign keys that cross that boundary are dropped:
-- certificate -> organization, and document -> certificate. The
-- app keeps document.certificate_id (renamed from org_certificate_id) as an
-- opaque id of the document's own leaf, unique per document.
--
-- Nothing has written the table before this migration, so the new
-- NOT NULL columns need no backfill.
--
-- Drops and constraint creation go through guarded procedures (V6 style)
-- so the migration also applies to schemas that drifted from V2.
-- ------------------------------------------------------------

DROP PROCEDURE IF EXISTS _v10_drop_foreign_key_if_exists;
DROP PROCEDURE IF EXISTS _v10_drop_index_if_exists;
DROP PROCEDURE IF EXISTS _v10_add_unique_if_missing;

DELIMITER //
CREATE PROCEDURE _v10_drop_index_if_exists(IN table_name_in VARCHAR(64),
                                           IN index_name_in VARCHAR(64))
BEGIN
    IF EXISTS (
        SELECT 1 FROM INFORMATION_SCHEMA.STATISTICS
        WHERE TABLE_SCHEMA = DATABASE()
          AND TABLE_NAME = table_name_in
          AND INDEX_NAME = index_name_in
    ) THEN
        SET @sql := CONCAT('ALTER TABLE `', table_name_in, '` DROP INDEX `', index_name_in, '`');
        PREPARE statement FROM @sql;
        EXECUTE statement;
        DEALLOCATE PREPARE statement;
    END IF;
END //

CREATE PROCEDURE _v10_drop_foreign_key_if_exists(IN table_name_in VARCHAR(64),
                                                  IN constraint_name_in VARCHAR(64))
BEGIN
    IF EXISTS (
        SELECT 1 FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS
        WHERE TABLE_SCHEMA = DATABASE()
          AND TABLE_NAME = table_name_in
          AND CONSTRAINT_NAME = constraint_name_in
          AND CONSTRAINT_TYPE = 'FOREIGN KEY'
    ) THEN
        SET @sql := CONCAT('ALTER TABLE `', table_name_in, '` DROP FOREIGN KEY `', constraint_name_in, '`');
        PREPARE statement FROM @sql;
        EXECUTE statement;
        DEALLOCATE PREPARE statement;
    END IF;
END //

-- Adds UNIQUE (column_name_in) under index_name_in unless some unique index
-- already covers exactly that single column.
CREATE PROCEDURE _v10_add_unique_if_missing(IN table_name_in VARCHAR(64),
                                            IN index_name_in VARCHAR(64),
                                            IN column_name_in VARCHAR(64))
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM INFORMATION_SCHEMA.STATISTICS unique_index
        WHERE unique_index.TABLE_SCHEMA = DATABASE()
          AND unique_index.TABLE_NAME = table_name_in
          AND unique_index.NON_UNIQUE = 0
          AND unique_index.COLUMN_NAME = column_name_in
          AND (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS index_column
               WHERE index_column.TABLE_SCHEMA = unique_index.TABLE_SCHEMA
                 AND index_column.TABLE_NAME = unique_index.TABLE_NAME
                 AND index_column.INDEX_NAME = unique_index.INDEX_NAME) = 1
    ) THEN
        SET @sql := CONCAT('ALTER TABLE `', table_name_in, '` ADD CONSTRAINT `', index_name_in,
                           '` UNIQUE (`', column_name_in, '`)');
        PREPARE statement FROM @sql;
        EXECUTE statement;
        DEALLOCATE PREPARE statement;
    END IF;
END //
DELIMITER ;

-- ------------------------------------------------------------
-- certificate (was org_certificate)
-- ------------------------------------------------------------

CALL _v10_drop_foreign_key_if_exists('org_certificate', 'fk_org_certificates_organization');

RENAME TABLE org_certificate TO certificate;

-- not_before / expiry_date stay DATETIME: a 20-year root outlives
-- TIMESTAMP's 2038 limit. Distinguished names hold the organization name
-- (up to 255 characters) twice, so subject and issuer get 1024.
ALTER TABLE certificate
    MODIFY COLUMN organization_id CHAR(36) NULL,
    MODIFY COLUMN issuer_name VARCHAR(1024) NOT NULL,
    ADD COLUMN cert_type ENUM('ROOT','INTERMEDIATE','LEAF') NOT NULL AFTER organization_id,
    ADD COLUMN subject_dn VARCHAR(1024) NOT NULL AFTER cert_type,
    ADD COLUMN issuer_certificate_id CHAR(36) NULL AFTER subject_dn,
    ADD COLUMN not_before DATETIME NOT NULL AFTER certificate_pem,
    ADD COLUMN revoked_at TIMESTAMP NULL AFTER active,
    ADD COLUMN revocation_reason ENUM('KEY_COMPROMISE','SUPERSEDED','CESSATION_OF_OPERATION','PRIVILEGE_WITHDRAWN') NULL AFTER revoked_at,
    ADD COLUMN compromised_at TIMESTAMP NULL AFTER revocation_reason,
    ADD CONSTRAINT fk_certificate_issuer
        FOREIGN KEY (issuer_certificate_id) REFERENCES certificate (id),
    ADD INDEX idx_certificate_organization_type_active (organization_id, cert_type, active);

-- ------------------------------------------------------------
-- symmetric_key
-- ------------------------------------------------------------

-- encrypted_key is AES-GCM output (nonce, ciphertext, tag) under the master
-- key named by master_key_version.
CREATE TABLE symmetric_key
(
    id                 CHAR(36)  NOT NULL,
    encrypted_key      BLOB      NOT NULL,
    master_key_version INT       NOT NULL,
    created_at         TIMESTAMP NOT NULL,
    PRIMARY KEY (id)
);

-- ------------------------------------------------------------
-- asymmetric_key
-- ------------------------------------------------------------

-- encrypted_private_key is the PKCS#8 key as AES-GCM output under the
-- symmetric key named by symmetric_key_id, which no other row may name.
CREATE TABLE asymmetric_key
(
    certificate_id        CHAR(36)  NOT NULL,
    symmetric_key_id      CHAR(36)  NOT NULL,
    encrypted_private_key BLOB      NOT NULL,
    created_at            TIMESTAMP NOT NULL,
    PRIMARY KEY (certificate_id),
    CONSTRAINT fk_asymmetric_key_certificate
        FOREIGN KEY (certificate_id) REFERENCES certificate (id),
    CONSTRAINT uc_asymmetric_key_symmetric_key UNIQUE (symmetric_key_id),
    CONSTRAINT fk_asymmetric_key_symmetric_key
        FOREIGN KEY (symmetric_key_id) REFERENCES symmetric_key (id)
);

-- ------------------------------------------------------------
-- document
-- ------------------------------------------------------------

CALL _v10_drop_foreign_key_if_exists('document', 'fk_documents_org_certificate');

ALTER TABLE document
    RENAME COLUMN org_certificate_id TO certificate_id,
    ADD COLUMN signed_at TIMESTAMP NULL AFTER issued_at;

-- The unique index below covers lookups by certificate_id, so V2's plain
-- index on the column goes.
CALL _v10_drop_index_if_exists('document', 'idx_documents_org_certificate_id');

-- One leaf per document (NULL for unsigned documents, which MySQL allows
-- any number of).
CALL _v10_add_unique_if_missing('document', 'uc_document_certificate', 'certificate_id');

-- V1 declared request_id UNIQUE; V2's column rebuild lost it.
CALL _v10_add_unique_if_missing('document', 'uc_document_request', 'request_id');

DROP PROCEDURE IF EXISTS _v10_drop_foreign_key_if_exists;
DROP PROCEDURE IF EXISTS _v10_drop_index_if_exists;
DROP PROCEDURE IF EXISTS _v10_add_unique_if_missing;
