ALTER TABLE chat_message_citations ADD COLUMN agent_excerpt VARCHAR(160);
COMMENT ON COLUMN chat_message_citations.agent_excerpt IS
    'Visible passage excerpt at answer time; a current-page citation may only include part of the source chunk';
