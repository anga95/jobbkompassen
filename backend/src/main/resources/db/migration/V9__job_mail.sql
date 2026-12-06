CREATE TABLE job_mail_review (
    message_id text PRIMARY KEY,
    received_on date NOT NULL,
    sender text NOT NULL,
    subject text NOT NULL,
    evidence text NOT NULL,
    application_id bigint REFERENCES job_application(id) ON DELETE SET NULL,
    state text NOT NULL CHECK (state IN ('PENDING', 'IGNORED', 'CONFIRMED'))
);
