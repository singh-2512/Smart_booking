"""Generates the Grafana dashboards in infra/observability/grafana/dashboards (OBS-03).

Dashboards are code: edit this file and run `python scripts/observability/build_dashboards.py`,
never edit the JSON by hand. `check_dashboards.py` then verifies every query against a live
Prometheus, so a panel can never silently show "No data" because a metric name is wrong.
"""
import json
from pathlib import Path

OUT = Path(__file__).resolve().parents[2] / "infra" / "observability" / "grafana" / "dashboards"
DS = {"type": "prometheus", "uid": "prometheus"}


class Board:
    def __init__(self):
        self.panels = []
        self.y = 0
        self.x = 0
        self.row_h = 0

    def row(self, title):
        self._newline()
        self.panels.append({"id": len(self.panels) + 1, "type": "row", "title": title, "collapsed": False,
                            "gridPos": {"x": 0, "y": self.y, "w": 24, "h": 1}, "panels": []})
        self.y += 1

    def panel(self, title, targets, kind="timeseries", w=8, h=8, unit=None, description=None):
        if self.x + w > 24:
            self._newline()
        panel = {"id": len(self.panels) + 1, "type": kind, "title": title, "datasource": DS,
                 "gridPos": {"x": self.x, "y": self.y, "w": w, "h": h},
                 "targets": [{"refId": chr(65 + i), "expr": expr, "legendFormat": legend}
                             for i, (expr, legend) in enumerate(targets)]}
        if unit:
            panel["fieldConfig"] = {"defaults": {"unit": unit}, "overrides": []}
        if description:
            panel["description"] = description
        self.panels.append(panel)
        self.x += w
        self.row_h = max(self.row_h, h)

    def _newline(self):
        if self.x:
            self.y += self.row_h
        self.x = 0
        self.row_h = 0


def dashboard(uid, title, board, templating=None):
    return {"uid": uid, "title": title, "schemaVersion": 39, "version": 1, "editable": False,
            "time": {"from": "now-30m", "to": "now"}, "refresh": "15s", "tags": ["smart-booking"],
            "templating": {"list": templating or []}, "panels": board.panels}


def quantiles(metric, labels="", by=""):
    group = f"le{', ' + by if by else ''}"
    return [(f"histogram_quantile({q}, sum by ({group}) (rate({metric}_bucket{labels}[5m])))",
             f"p{int(q * 100)}" + (f" {{{{{by}}}}}" if by else "")) for q in (0.5, 0.95, 0.99)]


def service_overview():
    b = Board()
    role = '{role="$role"}'
    b.panel("Instances up", [(f'sum(up{role})', "up")], kind="stat", w=6)
    b.panel("HTTP requests per second by status",
            [(f'sum by (status) (rate(http_server_requests_seconds_count{role}[1m]))', "{{status}}")], w=18)
    b.panel("HTTP latency percentiles (all endpoints)",
            quantiles("http_server_requests_seconds", role), w=12, unit="s")
    b.panel("HTTP p95 latency by endpoint",
            [(f'histogram_quantile(0.95, sum by (le, uri) (rate(http_server_requests_seconds_bucket{role}[5m])))',
              "{{uri}}")], w=12, unit="s")
    b.panel("JVM heap used", [(f'sum(jvm_memory_used_bytes{{role="$role", area="heap"}})', "heap")], w=12,
            unit="bytes")
    b.panel("Database connections (Hikari)", [(f'sum(hikaricp_connections_active{role})', "active"),
                                               (f'sum(hikaricp_connections_pending{role})', "pending")], w=12)
    role_var = [{"name": "role", "label": "Role", "type": "custom", "query": "api,worker",
                 "current": {"text": "api", "value": "api"},
                 "options": [{"text": "api", "value": "api", "selected": True},
                             {"text": "worker", "value": "worker", "selected": False}]}]
    return dashboard("smart-booking-overview", "Smart Booking — Service overview", b, role_var)


def booking_operations():
    b = Board()
    b.row("Bookings and API (role api)")
    b.panel("Booking conflicts per minute", [('sum(rate(booking_conflicts_total[5m])) * 60', "409 conflicts")],
            w=8, description="Holds refused by the exclusion constraint (OBS-08). Expected under contention.")
    b.panel("HTTP 5xx ratio", [('sum(rate(http_server_requests_seconds_count{role="api", status=~"5.."}[5m])) '
                                '/ clamp_min(sum(rate(http_server_requests_seconds_count{role="api"}[5m])), 1e-9)',
                                "5xx / all")], w=8, unit="percentunit")
    b.panel("Hold creation latency", quantiles("http_server_requests_seconds",
                                               '{role="api", uri="/api/v1/bookings/holds", method="POST"}'),
            w=8, unit="s")
    b.panel("Rate-limit decisions per minute",
            [('sum by (rule, outcome) (rate(ratelimit_decisions_total[5m])) * 60', "{{rule}} {{outcome}}")], w=12,
            description="Limited requests per rule (OBS-08, REDIS-08).")
    b.panel("Redis failures per minute",
            [('sum by (rule, policy) (rate(ratelimit_redis_failures_total[5m])) * 60', "rate limit {{rule}} ({{policy}})"),
             ('sum by (cache) (rate(cache_requests_total{result="error"}[5m])) * 60', "cache {{cache}}")], w=12,
            description="Rate limiter fallback decisions and cache read errors (REDIS-08, REDIS-10).")
    b.panel("Catalogue cache hit ratio",
            [('sum by (cache) (rate(cache_requests_total{result="hit"}[5m])) / '
              'clamp_min(sum by (cache) (rate(cache_requests_total{result=~"hit|miss"}[5m])), 1e-9)', "{{cache}}")],
            w=12, unit="percentunit")
    b.panel("Cache requests per second by result",
            [('sum by (cache, result) (rate(cache_requests_total[5m]))', "{{cache}} {{result}}")], w=12)

    b.row("Outbox relay and notifications (role worker)")
    b.panel("Outbox backlog (PENDING + IN_FLIGHT)", [('max(outbox_backlog)', "rows")], w=6, kind="stat")
    b.panel("Outbox publish delay (commit → SQS)", quantiles("outbox_publish_delay_seconds"), w=9, unit="s")
    b.panel("Outbox publications and failures per minute",
            [('sum(rate(outbox_published_total[5m])) * 60', "published"),
             ('sum(rate(outbox_publish_failures_total[5m])) * 60', "failed attempts"),
             ('sum(increase(outbox_parked_total[15m]))', "parked (15 min)"),
             ('sum(increase(outbox_leases_lost_total[15m]))', "leases lost (15 min)")], w=9,
            description="OBS-09. Parked events need an operator; lost leases mean a duplicate publication.")
    b.panel("Notifications per minute by outcome",
            [('sum by (outcome) (rate(notifications_processed_total[5m])) * 60', "{{outcome}}")], w=12,
            description="OBS-10. 'failed' is retried through SQS; 'duplicate' is absorbed redelivery.")
    b.panel("Queue and dead-letter depth", [('max(notifications_queue_depth)', "queue"),
                                           ('max(notifications_dlq_depth)', "dead-letter queue")], w=12,
            description="Refreshed every 60 s. Any DLQ message needs investigation (OBS-07).")

    b.row("Expiry worker (role worker)")
    b.panel("Holds expired by the worker per minute", [('sum(rate(holds_expired_total[5m])) * 60', "expired")], w=8)
    b.panel("Hold expiry lag (expiry time → released)", quantiles("holds_expiry_lag_seconds"), w=8, unit="s",
            description="OBS-11. Bounded by app.worker.expiry-interval when the worker is healthy.")
    b.panel("Expiry run duration and failures", quantiles("expiry_run_seconds")[1:2]
            + [('sum(increase(expiry_failures_total[15m]))', "failures (15 min)")], w=8)
    return dashboard("smart-booking-operations", "Smart Booking — Booking operations", b)


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    for name, board in [("service-overview.json", service_overview()),
                        ("booking-operations.json", booking_operations())]:
        (OUT / name).write_text(json.dumps(board, indent=1, ensure_ascii=False) + "\n", encoding="utf-8",
                                newline="\n")  # LF on Windows too (.gitattributes)
        print(f"wrote {OUT / name} ({len(board['panels'])} panels)")


if __name__ == "__main__":
    main()
