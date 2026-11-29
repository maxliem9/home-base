-- #654: per-user token version. Every JWT carries it as the "tv" claim; authentication rejects a
-- token whose version no longer matches. A password change or "Überall abmelden" bumps it, which
-- revokes every session of that user at once. Legacy tokens without the claim count as 0, so the
-- rollout logs nobody out.
ALTER TABLE users ADD COLUMN token_version INTEGER NOT NULL DEFAULT 0;
