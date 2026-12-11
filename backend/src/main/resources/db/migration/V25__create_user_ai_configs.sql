CREATE TABLE user_ai_configs (
    user_id BIGINT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    chat_model VARCHAR(64) NOT NULL,
    encrypted_key TEXT NOT NULL,
    key_suffix VARCHAR(4) NOT NULL
);
