#!/usr/bin/env python3
"""Execute the prepared HTTP/SSE workload and persist bounded load-test evidence.

The default mode is a non-mutating preflight.  ``--execute`` is deliberately
required before any task is submitted, so preparing a batch cannot accidentally
start a pressure test.
"""

from __future__ import annotations

import argparse
import json
import os
import statistics
import time
import urllib.error
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]


def read_json(path: Path):
    with path.open(encoding="utf-8") as stream:
        return json.load(stream)


def request_json(url: str, method: str, payload=None, headers=None, timeout=30):
    body = None if payload is None else json.dumps(payload, ensure_ascii=False).encode()
    request = urllib.request.Request(url, data=body, method=method)
    for key, value in (headers or {}).items():
        request.add_header(key, value)
    if body is not None:
        request.add_header("Content-Type", "application/json")
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return json.loads(response.read().decode()), response.headers


def parse_sse(stream):
    event, event_id, data = None, None, []
    for raw in stream:
        line = raw.decode("utf-8", errors="replace").rstrip("\r\n")
        if not line:
            if data:
                yield {"event": event, "id": event_id, "data": "\n".join(data)}
            event, event_id, data = None, None, []
        elif line.startswith("event:"):
            event = line[6:].strip()
        elif line.startswith("id:"):
            event_id = line[3:].strip()
        elif line.startswith("data:"):
            data.append(line[5:].lstrip())
    if data:
        yield {"event": event, "id": event_id, "data": "\n".join(data)}


def headers(args, idem=None):
    result = {"Accept": "application/json, text/event-stream",
              "X-Tenant-Id": args.tenant, "X-User-Id": args.user}
    if idem:
        result["Idempotency-Key"] = idem
    return result


def run_case(args, case, ordinal):
    started = time.monotonic()
    base = args.base.rstrip("/")
    idem = str(uuid.uuid4())
    record = {"ordinal": ordinal, "case_id": case["case_id"], "group": case["group"],
              "mode": case["mode"], "idempotency_key": idem, "submitted": False}
    try:
        conversation, _ = request_json(base + "/api/v1/conversations", "POST",
                                       {"mode": case["mode"]}, headers(args), args.timeout)
        conversation_id = conversation.get("conversationId") or conversation.get("id")
        if not conversation_id:
            raise ValueError("create conversation response has no conversation id")
        payload = {"content": case["content"], "previousAssistantMessageId": None}
        task, _ = request_json(base + "/api/v1/conversations/" + conversation_id +
                               "/tasks/submit", "POST", payload, headers(args, idem), args.timeout)
        task_id = task.get("taskId") or task.get("id")
        if not task_id:
            raise ValueError("submit response has no task id")
        record.update({"submitted": True, "conversation_id": conversation_id, "task_id": task_id})
        event_url = base + "/api/v1/tasks/" + task_id + "/events"
        request = urllib.request.Request(event_url, headers=headers(args))
        events = []
        terminal = None
        with urllib.request.urlopen(request, timeout=args.timeout) as response:
            for item in parse_sse(response):
                event_name = item.get("event") or "message"
                events.append(event_name)
                if event_name in ("task_completed", "task_failed", "task_cancelled"):
                    terminal = event_name
                    break
        status, _ = request_json(base + "/api/v1/tasks/" + task_id + "/status", "GET",
                                 headers=headers(args), timeout=args.timeout)
        record.update({"terminal_event": terminal, "status": status.get("status"),
                       "events_count": len(events), "events": events[-32:]})
        record["success"] = terminal == "task_completed" and status.get("status") == "COMPLETED"
    except (urllib.error.URLError, TimeoutError, ValueError, json.JSONDecodeError) as exc:
        record.update({"success": False, "error_type": type(exc).__name__, "error": str(exc)[:240]})
    record["elapsed_ms"] = round((time.monotonic() - started) * 1000, 2)
    return record


def preflight(args, cases, workload):
    if not cases:
        raise ValueError("agent-cases.json contains no cases")
    expected = {"cpu_cores_per_agent": 8, "memory_gib_per_agent": 16}
    actual = workload.get("production_reference", {})
    if actual != {"agent_instances": 1, **expected}:
        raise ValueError("workload production_reference must remain one 8C/16G agent")
    if args.concurrency < 1 or args.concurrency > 128:
        raise ValueError("concurrency must be in [1, 128]")
    return {"ready": True, "execute": args.execute, "base": args.base,
            "cases": len(cases), "concurrency": args.concurrency,
            "production_reference": {"cpu": "8C", "memory": "16GiB"},
            "warning": "preflight only; no task submitted" if not args.execute else None}


def summarize(records):
    groups = {}
    for item in records:
        bucket = groups.setdefault(item["group"], [])
        bucket.append(item)
    result = {}
    for group, values in groups.items():
        durations = [v["elapsed_ms"] for v in values if "elapsed_ms" in v]
        result[group] = {"submitted": sum(v.get("submitted", False) for v in values),
                         "success": sum(v.get("success", False) for v in values),
                         "total": len(values), "p50_ms": percentile(durations, 50),
                         "p95_ms": percentile(durations, 95), "p99_ms": percentile(durations, 99)}
    return result


def percentile(values, percent):
    if not values:
        return None
    values = sorted(values)
    index = (len(values) - 1) * percent / 100
    low, high = int(index), min(int(index) + 1, len(values) - 1)
    return round(values[low] + (values[high] - values[low]) * (index - low), 2)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", default="http://127.0.0.1:8000")
    parser.add_argument("--data", type=Path, default=ROOT / ".local/loadtest/prepared-v7")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--concurrency", type=int, default=1)
    parser.add_argument("--limit", type=int, default=0)
    parser.add_argument("--timeout", type=float, default=90)
    parser.add_argument("--tenant", default=os.getenv("LOADTEST_TENANT", "local-tenant"))
    parser.add_argument("--user", default=os.getenv("LOADTEST_USER", "local-user"))
    parser.add_argument("--execute", action="store_true", help="submit tasks; omitted means preflight")
    args = parser.parse_args()
    workload = read_json(args.data / "agent-cases.json")["workload"]
    cases = read_json(args.data / "agent-cases.json")["cases"]
    check = preflight(args, cases, workload)
    if args.output.exists():
        if not args.output.is_dir() or any(args.output.iterdir()):
            raise ValueError("output must be a new empty batch directory")
    else:
        args.output.mkdir(parents=True)
    (args.output / "preflight.json").write_text(json.dumps(check, ensure_ascii=False, indent=2), encoding="utf-8")
    if not args.execute:
        print(json.dumps(check, ensure_ascii=False))
        return 0
    selected = cases[:args.limit or len(cases)]
    with ThreadPoolExecutor(max_workers=args.concurrency) as pool:
        futures = [pool.submit(run_case, args, case, i) for i, case in enumerate(selected)]
        records = [future.result() for future in as_completed(futures)]
    records.sort(key=lambda item: item["ordinal"])
    (args.output / "tasks.jsonl").write_text("\n".join(json.dumps(x, ensure_ascii=False) for x in records) + "\n", encoding="utf-8")
    summary = {"production_reference": {"cpu": "8C", "memory": "16GiB"},
               "concurrency": args.concurrency, "records": len(records), "groups": summarize(records)}
    (args.output / "summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(summary, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
