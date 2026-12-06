CREATE TABLE distance_job_chatgpt_assessment (
    job_id TEXT NOT NULL REFERENCES distance_job(id) ON DELETE CASCADE,
    cv_id BIGINT NOT NULL REFERENCES application_document(id) ON DELETE CASCADE,
    fingerprint TEXT NOT NULL,
    context_key TEXT NOT NULL,
    model TEXT NOT NULL,
    prompt_version TEXT NOT NULL,
    score INT NOT NULL CHECK (score BETWEEN 0 AND 100),
    reason TEXT NOT NULL,
    gap TEXT NOT NULL,
    assessed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (job_id, cv_id, fingerprint, context_key)
);

CREATE TABLE distance_job_preferences (
    singleton BOOLEAN PRIMARY KEY CHECK (singleton),
    preferences TEXT NOT NULL
);

CREATE TABLE screening_draft_history (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    source TEXT NOT NULL,
    ad_id TEXT NOT NULL,
    revision UUID NOT NULL,
    event TEXT NOT NULL,
    payload JSONB NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    FOREIGN KEY (source, ad_id) REFERENCES screening_draft (source, ad_id) ON DELETE CASCADE
);

CREATE INDEX screening_draft_history_ad ON screening_draft_history (source, ad_id, id DESC);

INSERT INTO screening_draft_history (source, ad_id, revision, event, payload)
SELECT source, ad_id, revision, 'legacy', payload FROM screening_draft;
