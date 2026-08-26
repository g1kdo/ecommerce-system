-- ============================================================
-- Phase 4 — security columns on Users
-- ============================================================
-- Run once against an existing database. The prod profile starts Hibernate with
-- ddl-auto=validate, so the application will refuse to boot until the schema
-- carries these three columns; dev (ddl-auto=update) adds them by itself and
-- does not need this script.
--
-- All three are additive and take defaults, so the statements are safe to run
-- against a populated table: existing rows become enabled, locally
-- authenticated accounts, which is what they already were.

-- Which identity provider vouches for the account. A GOOGLE row still carries a
-- password_hash - the column is NOT NULL - but it holds a random value nobody
-- has the input to, so there is no password to sign in with. This column is
-- what distinguishes "has no usable password" from "forgot their password".
ALTER TABLE Users
    ADD COLUMN IF NOT EXISTS auth_provider VARCHAR(20) NOT NULL DEFAULT 'LOCAL';

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_users_auth_provider') THEN
        ALTER TABLE Users
            ADD CONSTRAINT ck_users_auth_provider
                CHECK (auth_provider IN ('LOCAL', 'GOOGLE'));
    END IF;
END $$;

-- The provider's own subject identifier. Null for local accounts, and not made
-- unique on its own: the same subject id from two providers would be a
-- different person, so uniqueness only means anything paired with the provider.
ALTER TABLE Users
    ADD COLUMN IF NOT EXISTS provider_id VARCHAR(120);

CREATE UNIQUE INDEX IF NOT EXISTS uk_users_provider
    ON Users (auth_provider, provider_id)
    WHERE provider_id IS NOT NULL;

-- Disabling is the reversible alternative to deleting, which the delete
-- endpoint refuses anyway once a user has orders. Read as an ABAC attribute on
-- every authorization decision, not only at login, so a disabled account loses
-- access to a resource it already holds a valid token for.
ALTER TABLE Users
    ADD COLUMN IF NOT EXISTS enabled BOOLEAN NOT NULL DEFAULT TRUE;

-- STAFF joins ADMIN and CUSTOMER. Some databases still carry the original
-- Phase 2 CHECK constraint that allows only ADMIN/CUSTOMER, so relax it here.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_users_role') THEN
        ALTER TABLE Users DROP CONSTRAINT ck_users_role;
    END IF;

    ALTER TABLE Users
        ADD CONSTRAINT ck_users_role
            CHECK (role IN ('ADMIN', 'CUSTOMER', 'STAFF'));
END $$;
