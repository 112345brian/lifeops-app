"""Audit log of agent-caused changes — the "what did LifeOps do?" feed, plus
enough info to undo the reversible ones.

One row per mutation in the `actions_log` bucket of the StateStore's log_lines
table: {"ts","domain","op","title","item_id","undoable","meta"?}, serialized
as a JSON line same as before (see StateStore.append_line/recent_lines).

This is distinct from history.jsonl (durable *completions* — when you did things)
and runs.jsonl (per-run summaries). The actions log is "mutations LifeOps made to
your calendar," so a surprising task appearing/vanishing is a grep away, and the
control panel can offer a one-tap undo. Undone item ids are tracked in the
actions_undone kv_state key so the feed greys them out and refuses a double-undo.
"""
import json, datetime


def log(domain, op, title, item_id=None, undoable=False, meta=None, *, state):
    """Record one mutation. `undoable` is only honored when there's an item_id to
    reverse (a created task → delete it). Best-effort: never raise into a domain."""
    rec = {"ts": datetime.datetime.now().isoformat(timespec="seconds"),
           "domain": domain, "op": op, "title": title,
           "item_id": item_id, "undoable": bool(undoable and item_id)}
    if meta:
        rec["meta"] = meta
    try:
        state.append_line(state.logs_path("actions.jsonl"), json.dumps(rec))
    except Exception:
        pass
    return rec


def recent(n=20, *, state):
    """Last n actions, newest first, each tagged with an `undone` flag."""
    undone = _undone_ids(state)
    out = []
    for line in state.recent_lines(state.logs_path("actions.jsonl"), n):
        try:
            r = json.loads(line)
        except Exception:
            continue
        r["undone"] = bool(r.get("item_id")) and r["item_id"] in undone
        out.append(r)
    return out


def _undone_ids(state):
    return set(state.load_json(state.logs_path("actions_undone.json"), default=[]))


def mark_undone(item_id, *, state):
    """Record that an action's item was reversed, so the feed won't offer undo
    again."""
    ids = _undone_ids(state)
    ids.add(item_id)
    state.save_json_atomic(state.logs_path("actions_undone.json"), sorted(ids))
