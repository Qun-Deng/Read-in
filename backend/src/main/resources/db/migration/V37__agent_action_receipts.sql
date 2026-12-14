-- Per-card receipts live and expire with the originating answer. Leave the proposed payload intact.
ALTER TABLE chat_messages ADD COLUMN agent_action_receipts JSONB;
