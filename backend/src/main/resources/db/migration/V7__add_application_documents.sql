CREATE TABLE application_document (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    kind varchar(20) NOT NULL CHECK (kind IN ('CV', 'COVER_LETTER')),
    title varchar(200) NOT NULL,
    pdf bytea,
    body text,
    CHECK ((pdf IS NULL) <> (body IS NULL))
);

ALTER TABLE job_application
    ADD COLUMN cv_id bigint REFERENCES application_document(id),
    ADD COLUMN cover_letter_id bigint REFERENCES application_document(id);
