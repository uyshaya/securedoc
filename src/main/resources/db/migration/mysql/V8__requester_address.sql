-- ------------------------------------------------------------
-- V8__requester_address.sql
--
-- Street-level address typed by the resident on /request/{slug}.
-- Barangay and city are not stored here: the request is already
-- scoped to one organization, and templates print the barangay and
-- city after the {{residentAddress}} marker.
--
-- All four columns are nullable. Requests submitted before V8 have
-- no address, and the form only requires a street or a sitio/purok
-- (urban addresses have streets, rural ones often only a purok).
-- ------------------------------------------------------------

ALTER TABLE requester
    ADD COLUMN house_number VARCHAR(50)  NULL AFTER contact_number,
    ADD COLUMN building     VARCHAR(100) NULL AFTER house_number,
    ADD COLUMN street       VARCHAR(150) NULL AFTER building,
    ADD COLUMN purok        VARCHAR(100) NULL AFTER street;
