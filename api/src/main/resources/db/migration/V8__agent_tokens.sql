CREATE TABLE agent_tokens
(
    id           BIGSERIAL PRIMARY KEY,
    user_id      BIGINT       NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    name         VARCHAR(100) NOT NULL,
    token_hash   VARCHAR(64)  NOT NULL,
    last_used_at TIMESTAMPTZ,
    revoked_at   TIMESTAMPTZ,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_agent_tokens_token_hash UNIQUE (token_hash)
);

CREATE INDEX idx_agent_tokens_user_id ON agent_tokens (user_id);

ALTER TABLE agent_tokens ENABLE ROW LEVEL SECURITY;
CREATE POLICY "app_full_access" ON agent_tokens FOR ALL USING (true) WITH CHECK (true);
