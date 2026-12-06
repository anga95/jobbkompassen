CREATE TABLE automation_setting (
    service TEXT PRIMARY KEY CHECK (service IN ('telegram', 'mail')),
    enabled BOOLEAN NOT NULL,
    schedule TEXT NOT NULL,
    detail TEXT NOT NULL
);
