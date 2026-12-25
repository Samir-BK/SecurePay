-- Separate authentication authority; no changes to payment or fraud evidence.
CREATE TABLE auth_sessions (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    role VARCHAR(20) NOT NULL CHECK (role IN ('CUSTOMER','ADMIN')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    absolute_expires_at TIMESTAMPTZ NOT NULL,
    idle_expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    CHECK (absolute_expires_at > created_at),
    CHECK (idle_expires_at > created_at AND idle_expires_at <= absolute_expires_at),
    CHECK (revoked_at IS NULL OR revoked_at >= created_at)
);
CREATE INDEX idx_auth_sessions_user ON auth_sessions(user_id);
CREATE INDEX idx_auth_sessions_expiry ON auth_sessions(absolute_expires_at);

CREATE TABLE auth_refresh_tokens (
    token_hash BYTEA PRIMARY KEY CHECK (octet_length(token_hash)=32),
    session_id UUID NOT NULL REFERENCES auth_sessions(id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    consumed_at TIMESTAMPTZ,
    CHECK (consumed_at IS NULL OR consumed_at >= created_at)
);
-- Retain consumed hashes until session cleanup to detect replay, but never store raw tokens.
CREATE UNIQUE INDEX uq_auth_refresh_current ON auth_refresh_tokens(session_id) WHERE consumed_at IS NULL;
CREATE INDEX idx_auth_refresh_session ON auth_refresh_tokens(session_id);
