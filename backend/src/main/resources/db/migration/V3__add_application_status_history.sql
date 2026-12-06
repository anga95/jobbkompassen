ALTER TABLE job_application
    ADD COLUMN status varchar(20) NOT NULL DEFAULT 'APPLIED',
    ADD CONSTRAINT job_application_status_valid
        CHECK (status IN ('APPLIED', 'REJECTED', 'INTERVIEW', 'IN_PROGRESS'));

CREATE TABLE application_status_history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    application_id bigint NOT NULL REFERENCES job_application(id) ON DELETE CASCADE,
    status varchar(20) NOT NULL CHECK (status IN ('APPLIED', 'REJECTED', 'INTERVIEW', 'IN_PROGRESS')),
    changed_on date NOT NULL
);

CREATE INDEX application_status_history_application_idx
    ON application_status_history (application_id, id);

INSERT INTO application_status_history (application_id, status, changed_on)
SELECT id, status, applied_on FROM job_application;
