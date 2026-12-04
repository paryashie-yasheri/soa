"""Merge legacy OrgDirectory SQL exports into one MinIO state object."""
import argparse
from datetime import datetime
import json
from pathlib import Path
import sys
import uuid


def merge(exports):
    state = {
        "version": str(uuid.uuid4()),
        "reports": {},
        "requestKeys": {},
        "cache": {},
        "documents": {},
        "events": [],
    }
    for path in exports:
        snapshot = json.loads(path.read_text())
        for field in ("reports", "documents"):
            if state[field].keys() & snapshot[field].keys():
                raise ValueError(f"{path}: duplicate IDs in {field}")
            state[field].update(snapshot[field])
        for key, entry in snapshot["requestKeys"].items():
            existing = state["requestKeys"].setdefault(key, entry)
            if existing != entry:
                print(f"{path}: retained the earlier mapping for duplicate idempotency key {key!r}", file=sys.stderr)
        for key, entry in snapshot["cache"].items():
            existing = state["cache"].get(key)
            if existing is None or datetime.fromisoformat(entry["expiresAt"]) > datetime.fromisoformat(existing["expiresAt"]):
                state["cache"][key] = entry
        state["events"].extend(snapshot["events"])
    state["events"].sort(key=lambda event: datetime.fromisoformat(event["at"]))
    return state


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("exports", type=Path, nargs="+", help="SQL exports in order of idempotency-key precedence")
    args = parser.parse_args()
    json.dump(merge(args.exports), sys.stdout, ensure_ascii=False)
