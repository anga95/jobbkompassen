CREATE TABLE screening_draft (
    source TEXT NOT NULL CHECK (source IN ('distance-jobs', 'saved-advertisements')),
    ad_id TEXT NOT NULL,
    revision UUID NOT NULL,
    payload JSONB NOT NULL,
    PRIMARY KEY (source, ad_id)
);
