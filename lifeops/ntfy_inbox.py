"""The one ntfy read path: a single poll cursor, id de-duplication, and a
per-consumer position over the messages it has fetched.

Three places used to poll the signal topic with their own cursor and their own
(or no) id de-duplication: ``runner.ingest`` (``ingest_state.ntfy_ts``),
``run_meal`` (``meal_state.lastSkip``) and ``run_catchup``
(``catchup_state.lastHandled``). The latter two advanced to the wall clock
rather than to the last message seen, and ntfy's ``since`` is inclusive, so a
message could be dropped or delivered twice. Now:

- the topic is polled with ONE cursor (``since`` = newest message time seen),
- a message id is stored once (``seen_ids``); a re-delivered id is ignored,
- fetched messages are kept (newest ``_KEEP``) and each consumer only has a
  position into them (``after_seq``), so ``ingest`` handling "gym" can never
  consume the ``catchup`` message meant for ``run_catchup``.

A consumer calls ``pending(name, state=, ntfy=)``, handles what it returns, then
``done(name, messages, state=)``; a crash in between replays those messages.

State lives in one StateStore document (``ntfy_inbox.json``). On first use it is
seeded from the three legacy cursors so no consumer loses or re-reads its place.
"""
INBOX_FILE = "ntfy_inbox.json"
_KEEP = 1000          # fetched messages retained
_KEEP_IDS = 2000      # message ids remembered for de-duplication

# consumer -> (legacy state document, legacy cursor key)
LEGACY_CURSORS = {
    "ingest": ("ingest_state.json", "ntfy_ts"),
    "meal": ("meal_state.json", "lastSkip"),
    "catchup": ("catchup_state.json", "lastHandled"),
}


def _key(m):
    """De-dup key: ntfy's own message id, else (id-less test/legacy payloads)
    the time + text."""
    return str(m.get("id") or f"{m.get('time', 0)}:{m.get('message', '')}")


def _int(v):
    try:
        return int(v)
    except (TypeError, ValueError):
        return 0


def _legacy_cursor(consumer, state):
    name, key = LEGACY_CURSORS[consumer]
    doc = state.load_json(state.logs_path(name), default={}, require_type=dict)
    return _int(doc.get(key))


def _fresh_doc(state):
    """First use: carry the three legacy cursors over. Each consumer resumes
    after its old cursor (a legacy cursor is the time of the last message it
    saw, and ntfy's ``since`` was inclusive, so +1); the shared poll starts at
    the oldest of them so nobody's unread messages are skipped."""
    cursors = {c: _legacy_cursor(c, state) for c in LEGACY_CURSORS}
    return {"since": min(cursors.values()), "seen_ids": [], "messages": [], "next_seq": 1,
            "consumers": {c: {"after_seq": 0, "not_before": v + 1 if v else 0}
                          for c, v in cursors.items()}}


def _load(state):
    """(document, whether it already existed in storage)."""
    doc = state.load_json(state.logs_path(INBOX_FILE), default=None, require_type=dict)
    if doc is None or not isinstance(doc.get("messages"), list):
        return _fresh_doc(state), False
    for k, v in (("seen_ids", []), ("consumers", {}), ("next_seq", 1), ("since", 0)):
        doc.setdefault(k, v)
    return doc, True


def _save(state, doc):
    state.save_json_atomic(state.logs_path(INBOX_FILE), doc)


def _fetch(doc, ntfy):
    """Poll once from the shared cursor; append messages whose id is new."""
    seen = set(doc["seen_ids"])
    changed = False
    for m in ntfy.poll(since=doc["since"]):
        k = _key(m)
        if k in seen:
            continue
        seen.add(k)
        doc["seen_ids"].append(k)
        doc["messages"].append({**m, "seq": doc["next_seq"]})
        doc["next_seq"] += 1
        doc["since"] = max(doc["since"], _int(m.get("time")))
        changed = True
    doc["seen_ids"] = doc["seen_ids"][-_KEEP_IDS:]
    doc["messages"] = doc["messages"][-_KEEP:]
    return changed


def pending(consumer, *, state, ntfy):
    """Messages this consumer has not finished with, oldest first (each carries
    its ``seq``). Reads through `ntfy` (anything with ``poll(since=)``). Raises whatever ``ntfy.poll`` raises, leaving state untouched."""
    doc, existed = _load(state)
    if _fetch(doc, ntfy) or not existed:
        _save(state, doc)
    pos = doc["consumers"].get(consumer, {})
    after, not_before = _int(pos.get("after_seq")), _int(pos.get("not_before"))
    return [dict(m) for m in doc["messages"]
            if m["seq"] > after and _int(m.get("time")) >= not_before]


def done(consumer, messages, *, state):
    """Mark `messages` (as returned by ``pending``) handled by `consumer`. With
    none, the consumer still catches up to everything fetched so far."""
    doc, _ = _load(state)
    pos = doc["consumers"].setdefault(consumer, {"after_seq": 0, "not_before": 0})
    upto = max([m["seq"] for m in messages], default=0)
    if not messages:
        upto = doc["next_seq"] - 1
    if upto > _int(pos.get("after_seq")):
        pos["after_seq"] = upto
    _save(state, doc)
