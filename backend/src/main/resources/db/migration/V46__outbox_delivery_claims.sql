ALTER TABLE domain_outbox
    ADD COLUMN claim_id uuid,
    ADD COLUMN claim_until timestamptz,
    DROP CONSTRAINT ck_domain_outbox_status;
ALTER TABLE domain_outbox ADD CONSTRAINT ck_domain_outbox_status
    CHECK (status IN ('PENDING','PUBLISHED','DEAD'));
CREATE INDEX idx_parse_recovery ON parse_jobs(updated_at)
    WHERE status IN ('PENDING','PARSING','INDEXING');
