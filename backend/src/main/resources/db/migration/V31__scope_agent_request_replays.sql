ALTER TABLE chat_messages ADD COLUMN agent_request_hash BYTEA;

COMMENT ON COLUMN chat_messages.agent_request_hash IS
    'SHA-256 of reading agent input and resolved reading boundary; only set on new USER turns';
