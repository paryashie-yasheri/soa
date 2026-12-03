# End-to-end and OpenAPI checks

Start Docker, then run from the repository root:

```bash
./gradlew e2eTest
```

The E2E task builds the complete Lab 3 Compose stack from `wildfly/compose.yaml`: PostgreSQL, WildFly, Consul, two Spring Boot replicas, HAProxy, and RustFS. `WildFlyStackE2ETest` talks to the real services over HTTPS and JDBC. It checks the previous organization/catalog XML API, CRUD and validation, the batched employee-count filter, internal token authorization, payroll snapshot, async report queue, idempotency, cache invalidation by source revision, CSV/PDF reads from S3, mock document decisions, Swagger/OpenAPI, CORS, and plaintext HTTP rejection.

The test task runs one fork and stops the Compose stack after execution, including on failure. Named PostgreSQL and RustFS volumes are preserved. `./gradlew lab3StackReset` explicitly deletes those local volumes and all their data. Do not run multiple branch stacks at once: Compose uses the stable project name `soa-lab3` and shared host ports.

The test report is in `e2e-tests/build/reports/tests/test`.

## OpenAPI examples

```bash
python3 -m pip install -r e2e-tests/requirements.txt
./gradlew :e2e-tests:openapiExamples
```

This reads both source specifications and executes all explicit XML examples against the disposable Compose stack. It checks request payloads, response XML, documented operations, and specified error responses. Failure cases use only the local test database and temporary upstream stubs. The script verifies the local container port mapping and database identity before making changes; it has no remote-target option.

The report is `e2e-tests/build/reports/openapi-examples.json`. Adding an explicit example requires a matching scenario in the runner. Live-document checks also verify that request schemas and examples match the source contracts.

The Swagger helper `scripts/swagger_examples.cjs` opens “Try it out” in a browser but never clicks “Execute”. It is read-only and can target a local UI through `SOA_SWAGGER_URL`.
