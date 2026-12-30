-- ------------------------------------------------------------
-- V13: certificate rows record when they were retired
-- ------------------------------------------------------------
-- An organization's intermediate is renewed automatically 60 days before it
-- expires (Phase 5b). The old one is retired, not revoked: active becomes
-- false and retired_at records the moment, which the owner's Certificates
-- page shows as the renewal date. A retired certificate still verifies the
-- documents it signed. DATETIME, like the other validity columns.
ALTER TABLE certificate
    ADD COLUMN retired_at DATETIME NULL AFTER active;
