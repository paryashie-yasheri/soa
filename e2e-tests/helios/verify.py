"""Exercise the Helios gateway, discovery, shared state, and report workflow."""
from concurrent.futures import ThreadPoolExecutor
import http.client
import json
import os
import shutil
import ssl
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

GATEWAY = 61815
CONSUL = 61818
CLUSTERED_CONSUL = os.environ.get("HELIOS_CONSUL_CLUSTER") == "1"
CALLERS = {"soa-orgdirectory-1": 61816, "soa-orgdirectory-2": 61817}
TLS = ssl.create_default_context(cafile="/server.crt")
REPORTS = "/orgdirectory/reports"
SCENARIO = (
    "<payrollForecastRequest><months>36</months><simulations>50000</simulations>"
    "<annualGrowthPercent>5</annualGrowthPercent><annualVolatilityPercent>15</annualVolatilityPercent>"
    "<seed>67332</seed></payrollForecastRequest>"
)


def request(port, path, status=200, *, method="GET", body=None, headers=None, tls=False, host="localhost", timeout=5):
    if tls:
        conn = http.client.HTTPSConnection(host, port, context=TLS, timeout=timeout)
    else:
        conn = http.client.HTTPConnection(host, port, timeout=timeout)
    request_headers = dict(headers or {})
    if body is not None:
        request_headers["Content-Type"] = "application/xml"
    try:
        conn.request(method, path, body=body, headers=request_headers)
        response = conn.getresponse()
        data = response.read()
        if response.status != status:
            raise AssertionError(f"{method} :{port}{path}: expected {status}, got {response.status}: {data[:500]!r}")
        return data, response.headers
    finally:
        conn.close()


def gateway(path, status=200, **kwargs):
    return request(GATEWAY, path, status, tls=True, host="app", **kwargs)


def eventually(description, check, timeout=45):
    deadline = time.monotonic() + timeout
    while True:
        try:
            return check()
        except (AssertionError, OSError, http.client.HTTPException) as error:
            if time.monotonic() >= deadline:
                raise AssertionError(f"Timed out waiting for {description}") from error
            time.sleep(1)


def passing(service, port=CONSUL):
    data, _ = request(port, f"/v1/health/service/{service}?passing=true")
    return {entry["Service"]["ID"]: entry["Service"]["Port"] for entry in json.loads(data)}


def expect_callers(expected):
    actual = passing("soa-orgdirectory")
    assert actual == expected, actual


def expect_no_passing(service):
    assert not passing(service), service


def maintenance(service_id, enabled, ports=None):
    if ports is None:
        ports = (CONSUL,) if CLUSTERED_CONSUL else (CONSUL, 61825)
    for port in ports:
        request(port, f"/v1/agent/service/maintenance/{service_id}?enable={str(enabled).lower()}", method="PUT")


def verify_raft_cluster():
    peers = []
    for port in (CONSUL, 61825):
        members = json.loads(request(port, "/v1/agent/members")[0])
        assert {member["Name"] for member in members if member["Status"] == 1} == {
            "soa-lab3", "soa-lab3-secondary",
        }
        config = json.loads(request(port, "/v1/operator/raft/configuration")[0])
        servers = config["Servers"]
        assert len(servers) == 2 and all(server["Voter"] for server in servers), config
        leaders = [server["Node"] for server in servers if server["Leader"]]
        assert len(leaders) == 1, config
        peers.extend(leaders)
        assert passing("soa-orgdirectory", port) == CALLERS
        assert passing("soa-organizations", port) == {"soa-organizations": 61813}
        assert passing("soa-minio", port) == {"soa-minio": 61823}
    assert peers[0] == peers[1], peers


def verify_quorum_lost(survivor):
    def unavailable():
        leader = json.loads(request(survivor, "/v1/status/leader")[0])
        assert leader == "", leader
        request(survivor, "/v1/health/service/soa-orgdirectory?passing=true&consistent", 500, timeout=20)
        request(survivor, "/v1/health/service/soa-organizations?passing=true&index=0&wait=30s", 500, timeout=20)

    eventually("loss of leader and HTTP service discovery", unavailable)
    print(f"Consul :{survivor} lost quorum and HTTP service discovery with its peer down")


def verify_consul_outage(failed, survivor):
    print(f"Testing discovery with Consul :{failed} stopped and :{survivor} serving")
    try:
        request(failed, "/v1/status/leader")
    except ConnectionRefusedError:
        pass
    else:
        raise AssertionError(f"Consul :{failed} is still reachable")

    def ready():
        assert passing("soa-orgdirectory", survivor) == CALLERS
        assert passing("soa-organizations", survivor) == {"soa-organizations": 61813}
        assert passing("soa-minio", survivor) == {"soa-minio": 61823}
        gateway("/_ready")  # Both caller slots require SRV records.
        request(CALLERS["soa-orgdirectory-1"], "/health")  # Its MinIO fallback is unusable.
        for port in CALLERS.values():
            request(port, "/order/name/false")
        gateway("/organizations")

    eventually("fresh discovery through the surviving agent", ready, timeout=120)
    report = submit("helios-shared-state")
    assert ET.fromstring(gateway(report)[0]).findtext("state") == "COMPLETED"

    # A fresh catalog change must reach both HTTP watchers. A cached/static
    # Organization Service address would continue serving this route.
    maintenance("soa-organizations", True, (survivor,))
    try:
        for port in CALLERS.values():
            eventually(f"caller :{port} seeing an empty catalog", lambda: request(port, "/order/name/false", 503))
    finally:
        maintenance("soa-organizations", False, (survivor,))
    eventually("rediscovery after a catalog change on the surviving agent", ready)
    print(f"Consul :{failed} outage passed")



def submit(key, port=None):
    if port is None:
        send = gateway
        prefix = REPORTS
    else:
        def send(path, status, **kwargs):
            return request(port, path, status, **kwargs)
        prefix = REPORTS.removeprefix("/orgdirectory")
    data, headers = send(f"{prefix}/payroll-forecast", 202, method="POST", body=SCENARIO,
                         headers={"Idempotency-Key": key})
    report = ET.fromstring(data)
    path = f"{REPORTS}/{report.findtext('id')}"
    assert headers["Location"] == path, headers
    return path


def await_report(path):
    def completed():
        state = ET.fromstring(gateway(path)[0]).findtext("state")
        if state == "FAILED":
            raise RuntimeError(f"Worker failed for {path}")
        assert state == "COMPLETED", state

    eventually(f"completion of {path}", completed)


def stage_release():
    release = Path("/release")
    caller = release / "caller" / "spring-orgdirectory-service-1.0.0.jar"
    primary = Path("/primary-quota")
    secondary = Path("/secondary-quota")

    # Count each new upload at full size and count WildFly's second copy
    # of each deployment. Existing files are already in the ZFS baseline.
    for artifact in ("organization-service.ear", "ui.war"):
        for package in ("upload", "wildfly"):
            target = primary / package
            target.mkdir(exist_ok=True)
            shutil.copyfile(release / "wildfly" / artifact, target / artifact)
    for artifact in (release / "driver").iterdir():
        if artifact.is_file():
            shutil.copyfile(artifact, primary / artifact.name)
    for account in (primary, secondary):
        shutil.copyfile(caller, account / caller.name)
    return primary, secondary


def check_disk_headroom(primary, secondary):
    minio_bytes = sum(path.stat().st_blocks * 512 for path in Path("/s3-data").rglob("*"))
    log_reserve = 8 * 1024 * 1024
    for account, runtime_bytes in ((primary, minio_bytes), (secondary, 0)):
        free = shutil.disk_usage(account).free
        assert free >= runtime_bytes + log_reserve, (
            f"{account}: {free:,} bytes after release staging, "
            f"{runtime_bytes + log_reserve:,} needed for test S3 data and log reserve"
        )
        print(f"{account}: {(free - runtime_bytes) / (1024 * 1024):.1f} MiB free after release and test data")


def verify():
    budgets = stage_release()
    print("Waiting for both callers and the Organization Service in Consul")
    eventually("both passing callers", lambda: expect_callers(CALLERS), timeout=180)
    assert list(passing("soa-organizations").values()) == [61813]
    assert list(passing("soa-minio").values()) == [61823]
    if CLUSTERED_CONSUL:
        eventually("shared Serf membership and Raft catalog", verify_raft_cluster)
        print("Both agents see the same two voters, leader, and service catalog")
    eventually("both routes installed in HAProxy", lambda: gateway("/_ready"))

    print("Checking HTTPS routing, the legacy redirect and XML APIs")
    _, headers = request(61811, "/ui/?demo=1", 308, host="app")
    assert headers["Location"] == f"https://app:{GATEWAY}/ui/?demo=1", headers
    assert b"<html" in gateway("/ui/")[0].lower()
    gateway("/ui/docs/")
    for spec in ("organization", "orgdirectory"):
        assert b"openapi:" in gateway(f"/ui/openapi/{spec}-service.yaml")[0]
    gateway("/openapi/organizations?format=JSON")
    gateway("/health")
    request(61811, "/organizations", tls=True, host="app")
    organization = (
        "<organization><name>Helios E2E</name><coordinates><x>1.5</x><y>2</y></coordinates>"
        "<annualTurnover>100</annualTurnover><type>COMMERCIAL</type>"
        "<postalAddress><street>Main street</street></postalAddress></organization>"
    )
    gateway("/organizations")
    data, _ = gateway("/organizations", 201, method="POST", body=organization)
    org = f"/organizations/{ET.fromstring(data).attrib['id']}"
    gateway(org)
    gateway(org, method="PUT", body=organization.replace("100", "110"))
    for path in ("grouped-by-name", "annual-turnover/less-than/200", "annual-turnover/unique"):
        gateway(f"/organizations/stats/{path}")
    employee_data, _ = gateway(f"{org}/employees", 201, method="POST", body=(
        "<employee><name>Ada</name><position>Engineer</position><salary>5000</salary></employee>"
    ))
    employee_id = ET.fromstring(employee_data).attrib["id"]
    gateway(f"{org}/employees")
    for path in ("employee-counts?minimum=1&maximum=1", "payroll-snapshot"):
        url = f"/organizations/internal/lab3/{path}"
        gateway(url, 401)
        gateway(url, headers={"X-Internal-Token": "helios-e2e-internal-token"})
    eventually("gateway discovery", lambda: gateway("/orgdirectory/order/name/false"))
    gateway("/orgdirectory/health")
    missing, headers = gateway("/orgdirectory/not-an-endpoint", 404)
    assert headers.get_content_type() == "application/xml", headers
    error = ET.fromstring(missing)
    assert error.findtext("code") == "404"
    assert error.findtext("message") == "Запрошенная ручка не найдена"
    assert b"Helios E2E" in gateway("/orgdirectory/filter/employees/1/1")[0]

    print("Submitting, polling, downloading and approving a report through the gateway")
    with ThreadPoolExecutor(max_workers=2) as executor:
        first, second = executor.map(lambda port: submit("helios-shared-state", port), CALLERS.values())
    assert first == second, (first, second)
    report = first
    assert submit("helios-shared-state") == report

    await_report(report)
    assert gateway(f"{report}/file?format=csv")[0].startswith(b"record_type,source_revision,")
    assert gateway(f"{report}/file?format=pdf")[0].startswith(b"%PDF-")
    request(61823, f"/soa-reports/reports/{report.rsplit('/', 1)[-1]}/1/report.pdf", 403)
    document = ET.fromstring(gateway(f"{report}/documents", method="POST")[0])
    assert document.findtext("state") == "SUBMITTED"
    document_path = f"{REPORTS}/documents/{document.findtext('id')}"
    assert ET.fromstring(gateway(document_path)[0]).findtext("state") == "SUBMITTED"
    decision = f"{document_path}/decision"
    approved = ET.fromstring(gateway(decision, method="POST", body="<decision>APPROVED</decision>")[0])
    assert approved.findtext("state") == "APPROVED"
    gateway(decision, 409, method="POST", body="<decision>REJECTED</decision>")

    print("Checking shared state and Consul-driven failover and recovery")
    direct_path = report.removeprefix("/orgdirectory")
    for port in CALLERS.values():
        assert ET.fromstring(request(port, direct_path)[0]).findtext("state") == "COMPLETED"
        assert ET.fromstring(request(port, document_path.removeprefix("/orgdirectory"))[0]).findtext("state") == "APPROVED"

    for caller in CALLERS:
        remaining = {service_id: port for service_id, port in CALLERS.items() if service_id != caller}
        maintenance(caller, True)
        try:
            eventually("the remaining passing caller", lambda: expect_callers(remaining))
            eventually("the existing report through the gateway", lambda: gateway(report))
            assert submit("helios-shared-state") == report
            assert gateway(f"{report}/file?format=pdf")[0].startswith(b"%PDF-")
            assert ET.fromstring(gateway(document_path)[0]).findtext("state") == "APPROVED"
        finally:
            maintenance(caller, False)
        eventually("both callers rejoining Consul", lambda: expect_callers(CALLERS))
    gateway(f"{org}/employees/{employee_id}", 204, method="DELETE")
    gateway(org, 204, method="DELETE")
    gateway(org, 404)
    print("Checking WildFly and MinIO discovery fallbacks")
    maintenance("soa-organizations", True)
    try:
        eventually("WildFly excluded from discovery", lambda: expect_no_passing("soa-organizations"))
        # Allow HAProxy to expire the SRV answer before exercising both backup routes.
        for _ in range(7):
            gateway("/organizations")
            request(61811, "/organizations", tls=True, host="app")
            time.sleep(1)
    finally:
        maintenance("soa-organizations", False)

    maintenance("soa-minio", True)
    try:
        eventually("MinIO excluded from discovery", lambda: expect_no_passing("soa-minio"))
        eventually("caller with unusable fallback loses storage access", lambda: request(CALLERS["soa-orgdirectory-1"], "/health", 503))
        request(CALLERS["soa-orgdirectory-2"], "/health")
    finally:
        maintenance("soa-minio", False)
    eventually("caller rediscovers MinIO", lambda: request(CALLERS["soa-orgdirectory-1"], "/health"))

    check_disk_headroom(*budgets)
    print("Helios deployment E2E passed")


if __name__ == "__main__":
    if len(sys.argv) == 1:
        verify()
    elif sys.argv[1] == "quorum-lost":
        verify_quorum_lost(int(sys.argv[2]))
    elif sys.argv[1] == "quorum-restored":
        eventually("both Raft voters and the shared catalog to recover", verify_raft_cluster)
        eventually("gateway discovery to recover", lambda: gateway("/_ready"))
        print("Raft quorum and gateway discovery recovered")
    else:
        verify_consul_outage(*map(int, sys.argv[1:]))
