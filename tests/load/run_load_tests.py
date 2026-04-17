"""Runs the k6 load scenarios against the local Compose stack and checks the database (OBS-12, OBS-13).

Steps: restart the API without rate limits (overlay file), create load users (registration through
the edge, then verified in SQL) and dedicated rooms, run each scenario in the grafana/k6 image on the
Compose network, stop Redis in the middle of the failure run, verify invariants directly in
PostgreSQL, write results/<timestamp>/summary.md, deactivate the load rooms and restore the API.

Usage (repository root, stack running):  python tests/load/run_load_tests.py [--quick]
"""
import datetime as dt
import json
import os
import platform
import subprocess
import sys
import threading
import time
import urllib.request
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
LOAD = ROOT / "tests" / "load"
K6_IMAGE = "grafana/k6:2.3.0"
NETWORK = "smart-booking_default"
EDGE = "http://localhost:3000"
PASSWORD = "load test passphrase 2026"  # local test accounts only
QUICK = "--quick" in sys.argv


def run(*cmd, check=True, capture=True):
    return subprocess.run(cmd, check=check, capture_output=capture, text=True, cwd=ROOT)


def sql(statement):
    out = run("docker", "compose", "exec", "-T", "postgres", "sh", "-c",
              f'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Atq -v ON_ERROR_STOP=1 -c "{statement}"')
    return out.stdout.strip()


def post(path, body):
    request = urllib.request.Request(EDGE + path, data=json.dumps(body).encode(), method="POST",
                                     headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=10) as response:
        return response.status


def api(overlay):
    files = ["-f", "docker-compose.yml"] + (["-f", "tests/load/docker-compose.load.yml"] if overlay else [])
    run("docker", "compose", *files, "up", "-d", "--wait", "api", "frontend")


def room(name):
    rid = str(uuid.uuid4())
    sql(f"INSERT INTO resources (id, name, resource_type, location, capacity, timezone, min_booking_minutes, "
        f"max_booking_minutes, booking_horizon_days, cancellation_cutoff_minutes, created_at, updated_at) "
        f"VALUES ('{rid}', '{name}', 'MEETING_ROOM', 'Load test floor', 6, 'Etc/UTC', 15, 240, 365, 0, now(), now())")
    sql(f"INSERT INTO resource_operating_hours (resource_id, day_of_week, opens_minute, closes_minute) "
        f"SELECT '{rid}', d, 0, 1440 FROM generate_series(1, 7) AS d")
    return rid


def k6(script, results, env, name):
    args = ["docker", "run", "--rm", "--network", NETWORK,
            "-v", f"{LOAD}:/scripts:ro", "-v", f"{results}:/results", "-v", f"{results}:/fixtures:ro"]
    for key, value in env.items():
        args += ["-e", f"{key}={value}"]
    args += [K6_IMAGE, "run", "--quiet", f"/scripts/{script}"]
    started = time.time()
    result = subprocess.run(args, capture_output=True, text=True, cwd=ROOT)
    (results / f"{name}.log").write_text(result.stdout + result.stderr, encoding="utf-8")
    print(f"   {name}: k6 exit {result.returncode} ({time.time() - started:.0f} s)")
    return result.returncode


def metrics(results, name):
    data = json.loads((results / f"{name}.json").read_text(encoding="utf-8"))["metrics"]
    def trend(key):
        values = data.get(key, {}).get("values", {})
        return {k: values.get(k) for k in ("med", "p(95)", "p(99)", "max")}
    out = {"requests": data["http_reqs"]["values"]["count"], "rps": data["http_reqs"]["values"]["rate"],
           "failed_rate": data["http_req_failed"]["values"]["rate"], "duration": trend("http_req_duration")}
    for key in data:
        if key.startswith("http_req_duration{name:"):
            out[key.split("name:")[1].rstrip("}")] = trend(key)
    for key in ("holds_won", "holds_refused", "holds_unexpected_status"):
        if key in data:
            out[key] = data[key]["values"]["count"]
    out["thresholds_ok"] = all(t.get("ok", True) for m in data.values() for t in m.get("thresholds", {}).values())
    return out


def environment():
    info = json.loads(run("docker", "info", "--format", "{{json .}}").stdout)
    return {"host": f"{platform.system()} {platform.release()} ({platform.machine()})",
            "docker_cpus": info.get("NCPU"), "docker_memory_gib": round(info.get("MemTotal", 0) / 2**30, 1),
            "docker": info.get("ServerVersion"), "k6": K6_IMAGE, "path": "k6 container → nginx edge → api (Compose)"}


def fmt_ms(seconds_or_ms):
    return "—" if seconds_or_ms is None else f"{seconds_or_ms:.0f}"


def main():
    stamp = dt.datetime.now().strftime("%Y%m%d-%H%M%S")
    results = LOAD / "results" / stamp
    results.mkdir(parents=True)
    run_id = uuid.uuid4().hex[:8]

    print("1. API without rate limits (overlay)")
    api(overlay=True)
    try:
        print("2. Fixtures: users and rooms")
        users = []
        for i in range(60):
            email = f"load-{run_id}-{i}@example.test"
            post("/api/v1/auth/register", {"email": email, "password": PASSWORD, "displayName": f"Load {i}"})
            users.append({"email": email, "password": PASSWORD})
        sql(f"UPDATE users SET email_verified_at = now() WHERE email LIKE 'load-{run_id}-%'")
        read_rooms = sql("SELECT id FROM resources WHERE active ORDER BY name LIMIT 6").split()
        contention_room = room(f"Load test room {run_id} contention")
        flow_rooms = [room(f"Load test room {run_id} flow {i}") for i in range(30)]
        fixtures = {"users": users, "readResources": read_rooms, "contentionResource": contention_room,
                    "flowResources": flow_rooms}
        (results / "fixtures.json").write_text(json.dumps(fixtures), encoding="utf-8")

        print("3. Scenarios")
        short = {"DURATION": "20s"} if QUICK else {}
        codes = {
            "reads": k6("reads.js", results, {"RATE": "100", **short}, "reads"),
            "contention": k6("contention.js", results, {"VUS": "50", "ROUNDS": "6" if QUICK else "24"}, "contention"),
            "booking-flow": k6("booking-flow.js", results, {"VUS": "30", **short}, "booking-flow"),
        }

        # Redis failure: reads keep working (cache fails open). Redis stops at 1/3, returns at 2/3.
        total = 30 if QUICK else 90
        def chaos():
            time.sleep(total / 3)
            run("docker", "compose", "stop", "redis")
            time.sleep(total / 3)
            run("docker", "compose", "start", "redis")
        thread = threading.Thread(target=chaos)
        thread.start()
        codes["redis-failure"] = k6("reads.js", results, {"RATE": "50", "DURATION": f"{total}s",
                                                          "SUMMARY_NAME": "redis-failure"}, "redis-failure")
        thread.join()

        print("4. Database invariants")
        overlaps = int(sql("SELECT count(*) FROM bookings a JOIN bookings b ON a.resource_id = b.resource_id "
                           "AND a.id < b.id AND a.status IN ('HELD','CONFIRMED') AND b.status IN ('HELD','CONFIRMED') "
                           "AND tstzrange(a.start_at, a.end_at, '[)') && tstzrange(b.start_at, b.end_at, '[)')"))
        per_slot = sql(f"SELECT count(*) FROM bookings WHERE resource_id = '{contention_room}' "
                       "AND status IN ('HELD','CONFIRMED') GROUP BY start_at").split()
        rounds = 6 if QUICK else 24
        invariants = {"overlapping_active_pairs": overlaps, "contended_slots": len(per_slot),
                      "max_active_per_slot": max(map(int, per_slot)) if per_slot else 0, "expected_slots": rounds}

        report = {"run": stamp, "environment": environment(), "k6_exit_codes": codes, "invariants": invariants,
                  "scenarios": {name: metrics(results, name) for name in codes}}
        (results / "report.json").write_text(json.dumps(report, indent=1), encoding="utf-8")
        print(json.dumps(report, indent=1))
    finally:
        print("5. Clean-up: deactivate load rooms, restore rate limits")
        sql("UPDATE resources SET active = false WHERE name LIKE 'Load test room %'")
        api(overlay=False)


if __name__ == "__main__":
    main()
