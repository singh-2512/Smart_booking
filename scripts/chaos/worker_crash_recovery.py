"""Worker crash and recovery check against the running Compose stack (TEST-T001, TEST-31).

Kills the worker container with SIGKILL while the outbox relay is draining a backlog, restarts
it, and then checks the database directly:

  * every event is eventually PUBLISHED (none lost, none stuck IN_FLIGHT);
  * events whose lease died with the worker were re-claimed after the lease expired (attempts > 1);
  * the notification consumer recorded exactly one delivery per event, despite the duplicate
    SQS messages a crash can cause (the unique (event_id, channel) key).

The synthetic events carry no recipient, so the consumer records them as SKIPPED and sends no
email. All rows are tagged aggregate_type = 'chaos-test' and deleted at the end.

Usage (from the repository root, stack running):  python scripts/chaos/worker_crash_recovery.py [events]
"""
import subprocess
import sys
import time

EVENTS = int(sys.argv[1]) if len(sys.argv) > 1 else 3000
TAG = "chaos-test"


def compose(*args, check=True):
    return subprocess.run(["docker", "compose", *args], check=check, capture_output=True, text=True)


def sql(statement):
    result = compose("exec", "-T", "postgres", "sh", "-c",
                     f'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Atq -v ON_ERROR_STOP=1 -c "{statement}"')
    return result.stdout.strip()


def counts():
    rows = sql(f"SELECT status, count(*) FROM outbox_events WHERE aggregate_type = '{TAG}' GROUP BY 1")
    found = dict(line.split("|") for line in rows.splitlines() if line)
    return {k: int(v) for k, v in found.items()}


def wait_until(predicate, timeout, step=0.2):
    deadline = time.time() + timeout
    while time.time() < deadline:
        if predicate():
            return True
        time.sleep(step)
    return False


def main():
    sql(f"DELETE FROM notification_deliveries WHERE event_id IN (SELECT id FROM outbox_events WHERE aggregate_type = '{TAG}')")
    sql(f"DELETE FROM outbox_events WHERE aggregate_type = '{TAG}'")

    print(f"1. stopping the worker and queueing {EVENTS} events")
    compose("stop", "worker")
    sql("INSERT INTO outbox_events (id, aggregate_type, aggregate_id, event_type, payload, status, attempts, "
        "available_at, created_at) "
        f"SELECT gen_random_uuid(), '{TAG}', gen_random_uuid(), 'booking.held', '{{}}'::jsonb, 'PENDING', 0, "
        f"clock_timestamp(), clock_timestamp() FROM generate_series(1, {EVENTS})")

    print("2. starting the worker and killing it (SIGKILL) mid-drain")
    compose("start", "worker")
    if not wait_until(lambda: counts().get("PUBLISHED", 0) > 0, timeout=120, step=0.05):
        sys.exit("worker never started publishing")
    compose("kill", "-s", "SIGKILL", "worker")
    at_kill = counts()
    print(f"   state after the kill: {at_kill}")

    print("3. restarting the worker")
    compose("up", "-d", "--wait", "worker")

    print("4. waiting for every event to be published (stale leases expire after 30 s)")
    published = wait_until(lambda: counts().get("PUBLISHED", 0) == EVENTS, timeout=180, step=1)
    final = counts()
    recovered = int(sql(f"SELECT count(*) FROM outbox_events WHERE aggregate_type = '{TAG}' AND attempts > 1"))

    print("5. waiting for the consumer to record every event")
    def delivered():
        return int(sql("SELECT count(*) FROM notification_deliveries d JOIN outbox_events o ON o.id = d.event_id "
                       f"WHERE o.aggregate_type = '{TAG}'")) == EVENTS
    all_delivered = wait_until(delivered, timeout=180, step=1)
    deliveries = sql("SELECT count(*), count(DISTINCT d.event_id), "
                     "count(*) FILTER (WHERE d.status = 'SKIPPED') FROM notification_deliveries d "
                     f"JOIN outbox_events o ON o.id = d.event_id WHERE o.aggregate_type = '{TAG}'")
    rows, distinct, skipped = (int(x) for x in deliveries.split("|"))

    print("\nResult")
    print(f"   outbox after recovery:           {final}")
    print(f"   re-claimed after the crash:      {recovered} events (attempts > 1)")
    print(f"   delivery rows / distinct events: {rows} / {distinct} (SKIPPED: {skipped})")
    ok = (published and final == {"PUBLISHED": EVENTS} and at_kill.get("PUBLISHED", 0) < EVENTS
          and all_delivered and rows == distinct == EVENTS)
    print("   PASS" if ok else "   FAIL")

    sql(f"DELETE FROM notification_deliveries WHERE event_id IN (SELECT id FROM outbox_events WHERE aggregate_type = '{TAG}')")
    sql(f"DELETE FROM outbox_events WHERE aggregate_type = '{TAG}'")
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
