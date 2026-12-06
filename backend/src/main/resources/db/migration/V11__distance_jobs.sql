CREATE TABLE distance_job (
    id TEXT PRIMARY KEY,
    source TEXT NOT NULL,
    advertisement JSONB NOT NULL,
    fingerprint TEXT NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    saved BOOLEAN NOT NULL DEFAULT FALSE
);

CREATE TABLE distance_job_assessment (
    job_id TEXT NOT NULL REFERENCES distance_job(id) ON DELETE CASCADE,
    cv_id BIGINT NOT NULL REFERENCES application_document(id) ON DELETE CASCADE,
    fingerprint TEXT NOT NULL,
    score INT NOT NULL CHECK (score BETWEEN 0 AND 100),
    reason TEXT NOT NULL,
    gap TEXT NOT NULL,
    PRIMARY KEY (job_id, cv_id)
);
