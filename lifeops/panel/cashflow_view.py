"""The forward discretionary-balance projection card (panel only)."""

CASHFLOW_FILE = "cashflow.json"


def cashflow(state, *, today):
    """Panel-only forward discretionary-balance projection (run_cashflow writes
    cashflow.json; no notifications by design). Adds a `bar_pct`
    per week for a simple inline bar, scaled to the starting balance. Shown only
    if it was computed on `today` (a datetime.date)."""
    c = state.load_json(state.logs_path(CASHFLOW_FILE))
    if not c or c.get("date") != today.isoformat():
        return None
    peak = max([c.get("start_balance", 0)] + [w.get("balance", 0) for w in c.get("weeks", [])] + [1])
    for w in c.get("weeks", []):
        w["bar_pct"] = max(0, min(100, round(100 * w.get("balance", 0) / peak))) if peak else 0
        w["negative"] = w.get("balance", 0) < 0
    return c
