CREATE TABLE users (
    id BIGSERIAL PRIMARY KEY,
    username VARCHAR(50) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    nickname VARCHAR(50),
    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_users_username UNIQUE (username)
);

COMMENT ON TABLE users IS 'Accounts authenticated with a username and password';
COMMENT ON COLUMN users.id IS 'Unique user identifier';
COMMENT ON COLUMN users.username IS 'Unique login name';
COMMENT ON COLUMN users.password_hash IS 'BCrypt password hash; never store plaintext';
COMMENT ON COLUMN users.nickname IS 'Optional display name';
COMMENT ON COLUMN users.created_at IS 'Account creation time';
COMMENT ON COLUMN users.updated_at IS 'Last update time; maintained by the application';
