-- Previous turns without a known visible prefix cannot be reused at a partial chunk.
ALTER TABLE chat_messages ADD COLUMN agent_visible_chars INTEGER
    CHECK (agent_visible_chars IS NULL OR agent_visible_chars >= 0);
