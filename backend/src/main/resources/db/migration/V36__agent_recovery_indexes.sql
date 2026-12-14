CREATE INDEX idx_reading_agent_unfinished ON agent_runs (created_at, id)
    WHERE agent_name = 'READING_AGENT' AND status = 'RUNNING';
CREATE INDEX idx_chat_pending_answers ON chat_messages (updated_at, id)
    WHERE role = 'ASSISTANT' AND status = 'PENDING';
