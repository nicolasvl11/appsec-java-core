-- A session keeps its id while its refresh token rotates. Existing tokens become one session each.
ALTER TABLE refresh_tokens ADD COLUMN session_id UUID        NOT NULL DEFAULT gen_random_uuid();
ALTER TABLE refresh_tokens ADD COLUMN started_at TIMESTAMPTZ NOT NULL DEFAULT NOW();
ALTER TABLE refresh_tokens ADD COLUMN ip         VARCHAR(45);
ALTER TABLE refresh_tokens ADD COLUMN user_agent VARCHAR(255);

UPDATE refresh_tokens SET started_at = created_at;

CREATE INDEX idx_refresh_tokens_session ON refresh_tokens (session_id);
