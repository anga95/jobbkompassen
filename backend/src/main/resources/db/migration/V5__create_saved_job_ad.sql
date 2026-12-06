CREATE TABLE saved_job_ad (
    jobsearch_id varchar(100) PRIMARY KEY,
    title text,
    employer text,
    publication_date text,
    application_deadline text,
    occupation_field text,
    is_it boolean NOT NULL,
    advertisement_url text,
    description text,
    saved_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP
);
