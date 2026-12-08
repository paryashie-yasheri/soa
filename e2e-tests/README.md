# End-to-end and OpenAPI checks

Start Docker, then run from the repository root:

```bash
./gradlew e2eTest
```

The E2E task builds the complete Lab 3 Compose stack from `wildfly/compose.yaml`: PostgreSQL, WildFly, Consul, two Spring Boot replicas, HAProxy, and MinIO. `WildFlyStackE2ETest` talks to the real services over HTTPS and JDBC. It checks the previous organization/catalog XML API, CRUD and validation, the batched employee-count filter, internal token authorization, payroll snapshot, async report queue, idempotency, cache invalidation by source revision, CSV/PDF reads from S3, mock document decisions, Swagger/OpenAPI, CORS, and plaintext HTTP rejection.

The test task runs one fork and stops the Compose stack after execution, including on failure. Named PostgreSQL and MinIO volumes are preserved. `./gradlew lab3StackReset` explicitly deletes those local volumes and all their data. Do not run multiple branch stacks at once: Compose uses the stable project name `soa-lab3` and shared host ports.

The test report is in `e2e-tests/build/reports/tests/test`.

## OpenAPI examples

```bash
python3 -m pip install -r e2e-tests/requirements.txt
./gradlew :e2e-tests:openapiExamples
```

This reads both source specifications and executes all explicit XML examples against the disposable Compose stack. It checks request payloads, response XML, documented operations, and specified error responses. Failure cases use only the local test database and temporary upstream stubs. The full suite verifies the local container port mapping and database identity before making changes.

The report is `e2e-tests/build/reports/openapi-examples.json`. Adding an explicit example requires a matching scenario in the runner. Live-document checks also verify that request schemas and examples match the source contracts.

The Swagger helper `scripts/swagger_examples.cjs` opens “Try it out” in a browser but never clicks “Execute”. It is read-only and can target a local UI through `SOA_SWAGGER_URL`.

## Helios deployment topology

```bash
./gradlew :e2e-tests:heliosE2e
```

This suite starts a fresh Compose project on one private Docker network with no
published ports. WildFly, both Spring replicas, HAProxy, both Consul agents and MinIO share
a network namespace to reproduce Helios loopback. PostgreSQL provides the
primary account login and default schema for WildFly. The stack uses the
Helios gateway template and unified gateway launcher. The client trusts the
generated local test certificate. The MinIO image builds the community source
tag corresponding to the FreeBSD binary observed on Helios. The stack also
uses the observed HAProxy and Consul releases and Java 21 for the callers.

The suite tests the public XML operations through the gateway, legacy HTTP
redirect and TLS passthrough, Consul discovery and replica exclusion/recovery,
concurrent submissions to both replicas, shared state during caller failover,
and the MinIO download and document workflow. It also checks that both HAProxy listeners use WildFly's SRV record
and its direct fallback, and that Spring uses the Consul HTTP API to discover
MinIO before falling back to the configured endpoint. Two outage cases stop
one Consul agent at a time and restart HAProxy and both callers. Each case
checks cold SRV and HTTP discovery and propagates a health change from the
surviving catalog to both callers. On failure the suite prints
service diagnostics before removing the isolated
containers, network and volumes. CI runs it, and it can be run locally with the command above.

The [Helios limits guide](../docs/helios-limitations.md) describes the
measured quotas, staging budgets, and per-service memory caps.

The environment uses Linux containers and local credentials. The deploy script
still checks SSH access and private configuration on Helios before updating it.

## Check a deployed Helios gateway

With PyYAML installed, run `./e2e-tests/scripts/verify-helios-openapi.sh`.
It opens a temporary loopback SSH forward, verifies TLS with the Helios
certificate, compares both bundled OpenAPI contracts and the WildFly
generated document, and checks representative GET responses and XML errors.
The full example suite uses disposable data and controlled failures in Compose.

### Two-server Consul experiment

Run the Helios suite with a shared two-server Consul cluster on the simulated
Helios host.

```bash
HELIOS_CONSUL_CLUSTER=1 ./gradlew :e2e-tests:heliosE2e
```

The secondary joins the primary's Serf LAN port. The primary registers the
services, and both servers answer from the same Raft-backed catalog. The test
checks membership, the two Raft voters, service discovery, reports and documents,
and recovery after restarting either Consul process. It also checks that
stopping either voter prevents strongly consistent catalog reads until quorum
returns. The regular E2E command still checks discovery with either independent
agent stopped.
