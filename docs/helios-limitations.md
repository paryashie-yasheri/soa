# Helios deployment limits

`helios` (`s389491`) and `helios2` (`s408614`) are accounts on one
FreeBSD host. They share loopback and the TCP/UDP port space. The primary
account runs WildFly, MinIO, HAProxy, the first Spring replica and the
primary Consul agent. The secondary account runs the second Spring replica
and the secondary Consul agent.
The replicas share PostgreSQL and MinIO. Each replica's queue, cache and
report metadata live in its own PostgreSQL schema. HAProxy uses source-IP affinity
to keep a client's report flow on the owning replica. Each caller's catalog entry has
a replica-specific tag, so its Consul SRV record maps to a stable HAProxy slot.
The deployment waits for both slots before declaring the gateway ready. If that replica leaves
the pool, the other replica can serve new reports and returns 404 for report
IDs it does not own.

One HAProxy process serves the HTTPS gateway on `61815` and the optional legacy listener. The legacy listener on `61811`
redirects HTTP to the gateway and passes TLS through to WildFly on
`127.0.0.1:61813`. Spring listens on loopback ports `61816` and `61817`.
Primary Consul HTTP and DNS use `61818` and `61822`. Secondary Consul HTTP and
DNS use `61825` and `61829`. Consul also uses TCP/UDP ports within each
agent's respective range, `61818–61822` and `61825–61829`. MinIO uses `61823`.

The two agents run independent single-node catalogs from the same service
definitions and perform their own health checks. This lets discovery continue
when either Consul process stops. A Helios reboot takes both catalogs offline.

## Disk quotas

Both accounts have a **1 GiB ZFS home quota**. On December 3, 2026, the
primary had about **88 MiB free** and the secondary about **741 MiB free**
before provisioning the second Consul binary. Reserve about **127 MiB** on
the secondary account for the installed FreeBSD binary.
Free space can change when logs, MinIO objects, or deployment artifacts grow.
Use the account quota to check headroom before uploading a release.
`df` reports the shared dataset's availability.

```bash
ssh helios 'zfs get -Hp -o property,value userquota@$(id -un),userused@$(id -un) export/home/studs'
ssh helios2 'zfs get -Hp -o property,value userquota@$(id -un),userused@$(id -un) export/home/studs'
```

The E2E test stages a full release against the measured free-space budgets.
It counts the uploaded EAR and UI WAR plus WildFly's copies, the Spring JAR
for each account, the JDBC module, the test's MinIO data, and an 8 MiB log
allowance per account. MinIO uses a disposable, quota-sized filesystem so its free-space checks
see a dedicated filesystem. The verifier counts its usage against the same
primary account budget as the release files.
The test models a release update with infrastructure
already installed. Use `HELIOS_PRIMARY_FREE_MIB` and
`HELIOS_SECONDARY_FREE_MIB` to replace the recorded headroom values locally.
Use the ZFS commands above to refresh these values before a local E2E run.
The dual-Consul failover suite passed with 79 MiB for the primary account
and 580 MiB for the secondary.
Build MinIO on a local Docker host. The stripped FreeBSD binary is about
106 MiB, so an account with 88 MiB free cannot stage a second copy.

## JVM and process budgets

On both accounts, plain `java -version` failed while trying to reserve about
29 GiB of heap. Java 21 started on both with the caller's bounded JVM flags.
The caller and migration launcher default to a 256 MiB maximum Java heap.
WildFly defaults to 384 MiB. JVM flags also bound the code cache and
compressed class space and expose two processors. The deployment also bounds
`keytool` to a 96 MiB Java heap so it can read and preserve the existing TLS
identity under the account limits.

The account-level FreeBSD resource-control rules were inaccessible from both
accounts. Docker applies explicit test budgets with extra swap disabled.
These are per-container cgroup ceilings and include memory beyond the Java
heap.

| Service | RAM ceiling | PID ceiling |
| --- | ---: | ---: |
| WildFly | 640 MiB | 160 |
| Spring, each replica | 448 MiB | 128 |
| MinIO | 384 MiB | 64 |
| Consul, each agent | 128 MiB | 64 |
| HAProxy | 96 MiB | 96 |

The memory ceilings sum to 1,696 MiB for the primary services and 576 MiB for
the secondary services. The local Docker namespace holder has a separate
16 MiB ceiling. The test reports peak cgroup memory for each service.
The Docker limits give a reproducible Linux workload check. A live Helios
deployment depends on the current FreeBSD account limits and quota headroom.
The secondary Consul process used about 106 MiB RSS after its first rollout.

## Verify locally

Run `./gradlew :e2e-tests:heliosE2e`. It uses one private Docker network
with disposable credentials and data. See the [E2E instructions](../e2e-tests/README.md)
for coverage and the [deployment guide](../doc/deploy.md) for server setup.
