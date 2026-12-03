# PostgreSQL for OrgDirectory reports

The caller replicas must use one shared database and schema. Run the provisioning file as the PostgreSQL administrator; it creates a dedicated login and schema without changing the existing `s389491` Lab 1/2 tables:

```bash
psql -d postgres -f ops/postgres/provision-orgdirectory-role.sql
psql -d studs
```

At the interactive `psql` prompt, set the role password without placing it in shell history:

```text
\password soa_orgdirectory
\q
```

Put the resulting connection URL, role and password in `.orgdirectory.env` on both deployment accounts. The Spring Liquibase migration runs as that role before the caller replicas start. The Organization Service continues to use its existing `s389491` schema and migrations.

If the database name differs from `studs`, edit the `GRANT CONNECT` and `\connect` lines before running. Review existing `orgdirectory` schema ownership before provisioning on an already-used database.
