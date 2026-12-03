-- Run as a PostgreSQL administrator on the shared Helios PostgreSQL instance.
-- This creates only the additive schema used by the report queue/cache/document workflow.
-- Set the role password interactively with `\password soa_orgdirectory` after this script.
DO $body$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'soa_orgdirectory') THEN
        EXECUTE 'CREATE ROLE soa_orgdirectory LOGIN';
    END IF;
END
$body$;

ALTER ROLE soa_orgdirectory LOGIN;
GRANT CONNECT ON DATABASE studs TO soa_orgdirectory;

\connect studs
CREATE SCHEMA IF NOT EXISTS orgdirectory AUTHORIZATION soa_orgdirectory;
GRANT USAGE, CREATE ON SCHEMA orgdirectory TO soa_orgdirectory;
