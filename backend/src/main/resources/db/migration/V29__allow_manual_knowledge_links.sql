-- Allow reader-confirmed manual links (e.g. from Reading Agent Human-in-the-Loop proposals).
ALTER TABLE knowledge_links DROP CONSTRAINT IF EXISTS ck_knowledge_links_origin;
ALTER TABLE knowledge_links ADD CONSTRAINT ck_knowledge_links_origin
    CHECK (origin IN ('AUTO', 'MIGRATED', 'MANUAL'));
