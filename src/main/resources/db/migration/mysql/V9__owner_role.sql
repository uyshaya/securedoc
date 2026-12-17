-- ------------------------------------------------------------
-- V9__owner_role.sql
--
-- Adds the OWNER staff role: one accountable person per organization
-- (typically the Punong Barangay) who will hold the signing root backup
-- and is the only role allowed on the certificates pages.
--
-- OWNER is appended to both ENUMs so the stored positions of the
-- existing values don't move.
-- ------------------------------------------------------------

ALTER TABLE staff
    MODIFY COLUMN role ENUM('STAFF','ADMIN','OWNER') NOT NULL DEFAULT 'STAFF';

ALTER TABLE audit_log
    MODIFY COLUMN actor_role ENUM('STAFF','ADMIN','SYSTEM','OWNER');

-- Promote each organization's longest-standing active ADMIN to OWNER,
-- skipping organizations that already have an OWNER. Ties on created_at
-- fall back to id so the pick is deterministic. The window function makes
-- MySQL materialize the derived table, which is what lets this UPDATE read
-- from the table it writes.
UPDATE staff promoted
    JOIN (SELECT candidate.id,
                 ROW_NUMBER() OVER (PARTITION BY candidate.organization_id
                                    ORDER BY candidate.created_at, candidate.id) AS seniority
          FROM staff candidate
          WHERE candidate.role = 'ADMIN'
            AND candidate.active = TRUE
            AND NOT EXISTS (SELECT 1
                            FROM staff existing_owner
                            WHERE existing_owner.organization_id = candidate.organization_id
                              AND existing_owner.role = 'OWNER')) ranked
    ON ranked.id = promoted.id AND ranked.seniority = 1
SET promoted.role = 'OWNER';
