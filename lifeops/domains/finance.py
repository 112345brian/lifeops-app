"""Finance domain: YNAB categorization, discretionary-spend alerts, cashflow projection."""
import datetime as _dt

from ..engines import ynab_engine
from ..ynab import usecases


def run_ynab(fs, budget, now, *, notifier, llm, policy, cover_order):
    """Thin orchestration: gather and decide (usecases.plan_triage, pure engine), let the
    LLM place novel payees (``llm`` is None when no key is configured), apply through the
    gateway, report what YNAB says it changed."""
    since = (now.date() - _dt.timedelta(days=120)).isoformat()
    draft = usecases.plan_triage(budget, since=since, policy=policy, cover_order=cover_order)
    plan = draft.plan
    # novel payees: the ONLY LLM call
    if llm is not None and plan.novel:
        names = [c.name for c in draft.categories if c.name not in policy.no_assign]
        ids = {c.name: c.id for c in draft.categories}
        choices = {}
        for t in plan.novel:
            cat = llm.categorize_unknown(t.payee, t.amount / 1000, names)
            if cat in ids:
                choices[t.id] = ids[cat]
        plan = ynab_engine.resolve_novel(plan, choices, draft.categories, policy)
    res = usecases.apply_triage(budget, plan)
    msg = (f"YNAB: categorized {res.categorized}, approved {res.approved}, "
           f"{res.novel} novel, {len(res.held)} held, covered {res.covered} cat(s)")
    if res.short:
        msg += f" (YNAB changed only {res.changed} of {res.sent} updates)"
    print("[ynab] " + msg)
    if res.approved or res.held or res.short:
        notifier.alert(msg)


def run_spend(fs, budget, now, *, notifier, spend_input):
    from ..engines import spend_engine
    inp = spend_input(fs, budget, now)
    out = spend_engine.plan(inp["events"], inp["fun_money"])
    if out["level"] != "none":
        notifier.alert_once("spend", out["text"], out["level"])
    print(f"[spend] {out['level']} (fun=${inp['fun_money']:.0f}, {len(inp['events'])} events)")


def run_cashflow(fs, budget, now, *, state, spend_input):
    """Panel-ONLY forward discretionary-balance projection (Monarch-style). No
    notifications by design — persists a 4-week curve the panel renders, from the
    current discretionary balance minus known upcoming paid social events."""
    try:
        sp = spend_input(fs, budget, now)
    except Exception as e:
        print(f"[cashflow] gather error: {e}"); return
    bal = round(sp.get("fun_money", 0))
    events = sorted(sp.get("events", []), key=lambda e: e.get("days_until", 999))
    running, weeks = bal, []
    for w in range(4):
        spent = sum(e.get("cost", 0) for e in events
                    if w * 7 <= e.get("days_until", 999) < (w + 1) * 7)
        running -= spent
        weeks.append({"week": w + 1, "spent": spent, "balance": round(running)})
    proj = {"date": now.date().isoformat(), "start_balance": bal, "weeks": weeks,
            "dips_below_zero": any(wk["balance"] < 0 for wk in weeks),
            "events": [{"label": e.get("label"), "days_until": e.get("days_until"),
                        "cost": e.get("cost"), "item_id": e.get("item_id"),
                        "item_type": e.get("item_type")} for e in events[:6]]}
    state.save_json_atomic(state.logs_path("cashflow.json"), proj)
    print(f"[cashflow] 4wk projected; dips={proj['dips_below_zero']}")
