-- ============================================================
-- Phase 5 — multi-factor authentication columns on Users
-- ============================================================
-- Run once against an existing database. The prod profile starts Hibernate with
-- ddl-auto=validate, so the application refuses to boot until the schema carries
-- these two columns; dev (ddl-auto=update) adds them by itself and does not need
-- this script.
--
-- Both are additive and take defaults, so the statements are safe against a
-- populated table: existing rows become accounts with no second factor, which is
-- what they already were.

-- The shared secret behind the time-based second factor, Base32.
--
-- Stored in plain text, and that is not an oversight. Unlike a password it has
-- to be readable in order to verify a code, so hashing it would make it useless.
-- The consequence is worth being explicit about: anyone who can read this column
-- can generate valid codes for that account, so it deserves the same protection
-- as password_hash - restricted grants, and encryption at rest on the volume.
--
-- Written only once the owner has confirmed a code against it. A secret saved at
-- generation time would lock out anyone whose scan failed, because they would
-- then need a factor they cannot produce in order to sign in and fix it.
ALTER TABLE Users
    ADD COLUMN IF NOT EXISTS mfa_secret VARCHAR(64);

-- Deliberately separate from mfa_secret being non-null: this is the flag that
-- says enrolment completed. A half-finished setup therefore leaves a secret
-- nobody is challenged against, rather than a factor its owner cannot satisfy.
ALTER TABLE Users
    ADD COLUMN IF NOT EXISTS mfa_enabled BOOLEAN NOT NULL DEFAULT FALSE;

-- An account cannot be marked as enrolled without something to verify against.
-- The reverse is allowed and meaningful - it is exactly the half-finished state
-- described above.
ALTER TABLE Users
    ADD CONSTRAINT ck_users_mfa_enrolled
        CHECK (mfa_enabled = FALSE OR mfa_secret IS NOT NULL);
