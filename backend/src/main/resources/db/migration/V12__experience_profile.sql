CREATE TABLE experience_profile (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    question VARCHAR(4000) NOT NULL CHECK (btrim(question) <> ''),
    facts VARCHAR(2000) NOT NULL CHECK (btrim(facts) <> ''),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
