ALTER TABLE chat_messages
    ADD COLUMN agent_owner uuid,
    ADD COLUMN agent_lease_until timestamptz,
    ADD COLUMN agent_cancel_requested boolean NOT NULL DEFAULT false;
CREATE INDEX idx_agent_pending_lease ON chat_messages(agent_lease_until)
    WHERE status='PENDING' AND agent_owner IS NOT NULL;
