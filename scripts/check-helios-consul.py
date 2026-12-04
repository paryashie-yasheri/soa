#!/usr/bin/env python3
"""Print and verify the live Helios Consul health checks over SSH."""

import json
import os
import shlex
import subprocess
import sys
from collections import defaultdict


def fetch(host, directory, path):
    command = (
        f'cd {shlex.quote(directory)} && '
        'read -r consul_url < consul-url && '
        f'curl -fsS --max-time 10 "${{consul_url%/}}/v1/{path}"'
    )
    return json.loads(subprocess.check_output(['ssh', host, command], text=True))


def main():
    host = os.environ.get('HOST', 'helios')
    directory = os.environ.get('REMOTE_DIR', '/home/studs/s389491/soa-lab2')
    expected = {'soa-organizations', 'soa-orgdirectory-1', 'soa-orgdirectory-2', 'soa-minio'}
    try:
        services = fetch(host, directory, 'agent/services')
        checks = fetch(host, directory, 'health/state/any')
    except (subprocess.CalledProcessError, ValueError) as error:
        print(f'Could not query Consul health on {host}: {error}', file=sys.stderr)
        return 1

    service_checks = defaultdict(list)
    for check in checks:
        service_checks[check['ServiceID']].append(check)

    healthy = True
    for service_id in sorted(expected | services.keys() | (service_checks.keys() - {''})):
        if service_id not in services and service_id not in service_checks:
            print(f'{service_id}: missing from Consul')
            healthy = False
            continue
        results = service_checks[service_id]
        status = ', '.join(f"{check['Name']}: {check['Status']}" for check in results)
        port = services.get(service_id, {}).get('Port', '?')
        print(f"{service_id} (port {port}): {status or 'no health checks'}")
        healthy &= bool(results) and all(check['Status'] == 'passing' for check in results)

    for check in service_checks['']:
        print(f"{check['Node']} ({check['Name']}): {check['Status']}")
        healthy &= check['Status'] == 'passing'
    return 0 if healthy else 1


if __name__ == '__main__':
    sys.exit(main())
