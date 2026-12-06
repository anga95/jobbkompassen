ALTER TABLE job_application ADD COLUMN jobsearch_id varchar(100) UNIQUE;

-- Link old applications only when exactly one has the canonical URL of a saved ad.
WITH matches AS (
    SELECT app.id, ad.jobsearch_id, count(*) OVER (PARTITION BY ad.jobsearch_id) AS application_count
    FROM job_application app
    JOIN saved_job_ad ad ON app.advertisement_url = ad.advertisement_url
    WHERE ad.advertisement_url = 'https://arbetsformedlingen.se/platsbanken/annonser/' || ad.jobsearch_id
)
UPDATE job_application app SET jobsearch_id = matches.jobsearch_id
FROM matches
WHERE app.id = matches.id AND matches.application_count = 1;
