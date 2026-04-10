"""Checks every Grafana panel query and alert rule against a live Prometheus (OBS-03).

For each PromQL expression: the query must succeed, and every metric it names must exist in
Prometheus. A missing metric is reported per panel, so a typo or a renamed meter cannot hide
behind an empty "No data" panel. Metrics created lazily (on first use) only exist after traffic:
run a little traffic through the stack first, or pass --allow-missing for those listed in LAZY.

Usage: python scripts/observability/check_dashboards.py [--prometheus http://localhost:9091]
"""
import json
import re
import sys
import urllib.parse
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DASHBOARDS = ROOT / "infra" / "observability" / "grafana" / "dashboards"
ALERTS = ROOT / "infra" / "observability" / "prometheus" / "alerts.yml"
FUNCTIONS = {"sum", "rate", "increase", "max", "min", "avg", "histogram_quantile", "clamp_min", "by", "up",
             "le", "count", "irate", "without", "on", "ignoring", "group_left", "group_right"}
# Counters that appear only after the first event of their kind (e.g. a parked outbox row).
LAZY = {"outbox_parked_total", "outbox_leases_lost_total", "expiry_failures_total", "ratelimit_redis_failures_total",
        "outbox_publish_failures_total"}


def get(base, path, **params):
    url = f"{base}{path}?{urllib.parse.urlencode(params)}" if params else f"{base}{path}"
    with urllib.request.urlopen(url, timeout=10) as response:
        return json.load(response)


def metric_names(expr):
    without_labels = re.sub(r"\{[^}]*\}", "", expr)
    without_strings = re.sub(r'"[^"]*"', "", without_labels)
    names = set(re.findall(r"[a-zA-Z_:][a-zA-Z0-9_:]*", without_strings))
    names = {n for n in names if n not in FUNCTIONS and not re.fullmatch(r"\d+(e-?\d+)?|e", n)}
    # Grouping labels inside by (...) are not metrics.
    for group in re.findall(r"by \(([^)]*)\)", without_strings):
        names -= {g.strip() for g in group.split(",")}
    return {n for n in names if n not in {"m", "s", "status", "uri", "method", "role", "rule", "policy", "cache",
                                          "result", "outcome", "type", "job"}}


def expressions():
    for file in sorted(DASHBOARDS.glob("*.json")):
        board = json.loads(file.read_text(encoding="utf-8"))
        for panel in board["panels"]:
            for target in panel.get("targets", []):
                yield f"{file.name} / {panel['title']}", target["expr"]
    for match in re.finditer(r"- alert: (\w+)\n\s+expr: \|?\n?((?:\s{10}.*\n)+|.*\n)", ALERTS.read_text(encoding="utf-8")):
        yield f"alerts.yml / {match.group(1)}", " ".join(match.group(2).split())


def main():
    base = sys.argv[sys.argv.index("--prometheus") + 1] if "--prometheus" in sys.argv else "http://localhost:9091"
    allow_missing = "--allow-missing" in sys.argv
    known = set(get(base, "/api/v1/label/__name__/values")["data"])
    failures = 0
    checked = 0
    for where, expr in expressions():
        checked += 1
        expr = expr.replace("$role", "api")
        result = get(base, "/api/v1/query", query=expr)
        missing = sorted(n for n in metric_names(expr) if n not in known and not (allow_missing and n in LAZY))
        if result.get("status") != "success" or missing:
            failures += 1
            print(f"FAIL {where}: {result.get('error') or 'missing ' + ', '.join(missing)}")
    print(f"{checked} expressions checked, {failures} failed")
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
