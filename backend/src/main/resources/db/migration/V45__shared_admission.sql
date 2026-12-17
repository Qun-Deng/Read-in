CREATE TABLE ai_admissions (
    permit_id uuid PRIMARY KEY,
    user_id bigint NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    admitted_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    active_until timestamptz
);
CREATE INDEX ai_admissions_reader ON ai_admissions(user_id,admitted_at);
CREATE INDEX ai_admissions_cleanup ON ai_admissions(admitted_at);

CREATE TABLE scheduler_leases (
    task_name text PRIMARY KEY,
    owner uuid NOT NULL,
    lease_until timestamptz NOT NULL
);
