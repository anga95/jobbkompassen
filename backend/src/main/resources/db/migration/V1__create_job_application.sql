CREATE TABLE job_application (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    title varchar(200) NOT NULL,
    employer varchar(200) NOT NULL,
    advertisement_url varchar(2048) NOT NULL DEFAULT '',
    applied_on date NOT NULL,
    notes varchar(2000) NOT NULL DEFAULT ''
);
