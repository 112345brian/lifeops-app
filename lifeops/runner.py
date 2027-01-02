"""Orchestrator — the cron entrypoint. Replaces the Claude 'daily-ops' routine.

Flow per domain: GATHER (clients) -> DECIDE (deterministic engine) -> APPLY (clients).
The LLM (lifeops.llm) is touched only for the judgment slivers. Per-domain
GATHER/DECIDE/APPLY logic lives in lifeops.domains.* — this module owns only
tiers, the run lock, and the wiring (bind_domains) that hands each domain its collaborators.

Run:  python -m lifeops.runner          # all wired domains
      python -m lifeops.runner gym      # one domain
"""
import sys, os, io, json, datetime, contextlib, functools, requests
from . import attendance, config, gather, lock, fcm, notify, ntfy, task_kinds, ntfy_inbox, weather as weather_client
from .db import Database, KeyValue
from .history import History
from . import llm as llm_module
from .llm import Llm
from .state_store import StateStore
from .workspace import Workspace
from .flowsavvy import new_flowsavvy_factory
from .ynab import adapter as ynab_adapter, rest_client
from .ynab.domain import HoldPolicy
from .domains._shared import (ScheduleChange, _push_with_ack, _mark_push_acked, _utc_iso)
from .domains import finance, household, jobsearch, planning
from .domains import social as social_domain

def _signal_actions(social):
    """ntfy signal body -> history action. `social` (SocialSettings) supplies the
    configured partner signal."""
    return {"gym": attendance.ATTENDED, "gym-nocount": attendance.UNCOUNTED,
            social.partner_signal: "partner", "hung friends": "friends",
            "fell-asleep": "sleep", "woke-up": "wake"}

def _classify(title, notes=None, *, social):
    t = (title or "").lower()
    # An explicitly configured partner task is more specific than a generic
    # "friend" mention in its notes. Guard against PARTNER_TASK being blank
    # (settable via the Settings page) -- "" is a substring of every string,
    # so an empty config value would otherwise match and misclassify every
    # single task as "partner".
    if social.partner_task and social.partner_task.lower() in t:
        return "partner"
    if gather._is_friend_hangout(title, notes, friend_names=social.friend_names):
        return "friends"
    return task_kinds.kind_of(title, notes)

def _heartbeat(heartbeat, ok):
    """Ping a healthchecks.io-style URL so external monitoring knows we're alive;
    if we ever stop, it notices the silence and alerts you. `heartbeat` is the
    HeartbeatSettings (blank url = off)."""
    if not heartbeat.url:
        return
    url = heartbeat.url if ok else heartbeat.url.rstrip("/") + "/fail"
    try:
        import urllib.request
        urllib.request.urlopen(url, timeout=10)
    except Exception:
        pass

def check_panel_health(now, *, state, notifier, http):
    """Watchdog for the lifeops.web panel process. This runs from a SEPARATE
    process (runner.py, invoked by LifeOps-signal/-tick/-daily) that doesn't
    depend on the panel being alive, so it can detect and alert on exactly
    the failure mode nothing else catches: the panel dying silently with no
    independent monitoring (confirmed 2026-07-12 -- it was killed multiple
    times with nothing paging anyone; a human had to notice the widget or
    dashboard was broken, potentially hours later). Sends at most one alert
    per continuous outage, and one recovery alert when it comes back, via
    ntfy directly (not through the panel -- alerts must work precisely when
    the panel doesn't)."""
    sp = state.logs_path("panel_health_state.json")
    st = {"down_since": None, "alerted": False}
    st.update(state.load_json(sp, default={}))
    try:
        # Any HTTP response at all (even a 401 with no token) proves the
        # process is up and listening -- this isn't checking auth, just
        # liveness, so no WEB_TOKEN is needed here.
        http.get("http://127.0.0.1:8765/api/status", timeout=5)
        is_up = True
    except Exception:
        is_up = False

    if is_up:
        if st["down_since"] and st["alerted"]:
            try:
                down_since = datetime.datetime.fromisoformat(st["down_since"])
                down_for_min = (now - down_since).total_seconds() / 60
                notifier.alert(f"LifeOps panel is back up (was down ~{down_for_min:.0f} min).")
            except Exception as e:
                print(f"[panel_health] recovery alert failed (non-fatal): {e}")
        st["down_since"] = None
        st["alerted"] = False
    else:
        if not st["down_since"]:
            st["down_since"] = now.isoformat(timespec="seconds")
        down_since = datetime.datetime.fromisoformat(st["down_since"])
        down_for_min = (now - down_since).total_seconds() / 60
        # A few missed ticks' grace before paging -- a single hiccup (e.g.
        # mid-restart from register_web.ps1's own RestartCount cycle)
        # shouldn't alert; a sustained outage should. LifeOps-signal's
        # ~2-min cadence means ~6 min is only 2-3 consecutive misses.
        if down_for_min >= 6 and not st["alerted"]:
            try:
                notifier.alert(f"⚠️ LifeOps panel unreachable for ~{down_for_min:.0f} min.",
                               priority="high")
                st["alerted"] = True
            except Exception as e:
                print(f"[panel_health] alert failed (non-fatal): {e}")
    state.save_json_atomic(sp, st)

def ingest(fs, now, *, history, state, local_kv, ntfy, social):
    """Harvest completions from ntfy signals + FlowSavvy check-offs into the
    permanent history log. Runs every cycle; cheap and deduped. `social`
    (SocialSettings) names the partner signal/task used to classify them."""
    signal_actions = _signal_actions(social)
    sp = state.logs_path("ingest_state.json")
    st = {"logged_ids": [], "handled_ntfy_msg_ids": []}
    st.update(state.load_json(sp, default={}))
    # Same ordered-list + set pairing as handled_msg_ids below, and for the
    # same reason: a plain set has no guaranteed order, so truncating one to
    # "the last 1000" after converting back to a list doesn't reliably keep
    # the most recently logged completions.
    logged_ids = list(st["logged_ids"])
    logged = set(logged_ids)
    # ntfy's own delivery guarantee isn't exactly-once (redelivery on
    # reconnect/retry is real), and the phone can also redeliver via a
    # re-tap if the app's optimistic local removal silently failed --
    # dedupe by ntfy's own per-message id so a replayed "complete:<id>"
    # doesn't re-fire fs.complete_task (relying on FlowSavvy's completion
    # endpoint being idempotent is a documented assumption elsewhere, not a
    # guarantee this code should also depend on with zero defense-in-depth).
    # Keep an ORDERED list (oldest-first) alongside a set for O(1) lookups --
    # a plain set has no guaranteed iteration order, so slicing it after
    # converting back to a list does not reliably keep the most-recently-
    # handled ids once the 1000-entry cap is hit, silently defeating this
    # dedup for a genuine redelivery of a recent message.
    handled_msg_ids = list(st["handled_ntfy_msg_ids"])
    handled_msg_id_set = set(handled_msg_ids)
    signals = ntfy_inbox.pending("ingest", state=state, ntfy=ntfy)
    for m in signals:
        raw_body = (m.get("message") or "").strip()
        body = raw_body.lower()
        ts = datetime.datetime.fromtimestamp(m["time"]).isoformat(timespec="seconds")
        act = signal_actions.get(body)
        if act:
            history.append(act, ts=ts, source="ntfy")
        elif body.startswith("sleep:"):   # real sleep duration (minutes) from the watch
            try:
                history.append("sleep_dur", ts=ts, source="ntfy",
                               meta={"minutes": int(float(body.split(":", 1)[1]))})
            except Exception:
                pass
        elif body.startswith("complete:"):
            # Widget checkbox tap, relayed via ntfy instead of a direct
            # Tailscale call to the panel -- the whole point being the phone
            # never needs tailnet connectivity just to check off a task. The
            # completed-tasks scan below (fs.list_items completed=True) picks
            # this up and logs it to history same as any other completion,
            # so there's nothing else to do here but tell FlowSavvy.
            # Extract the id from raw_body, NOT the lowercased body -- a
            # FlowSavvy task id isn't guaranteed to be safely lowercasable
            # (currently numeric in practice, but the field is a plain
            # String client-side with no case contract), and mangling it
            # here would 404 silently forever with no user-visible failure.
            tid = raw_body.split(":", 1)[1].strip()
            msg_id = m.get("id")
            if not tid:
                print("[ingest] complete signal missing a task id, skipping")
            elif msg_id and msg_id in handled_msg_id_set:
                pass  # already processed this exact ntfy message once
            else:
                try:
                    fs.complete_task(tid)
                    fs.recalculate()
                except Exception as e:
                    print(f"[ingest] complete signal failed for {tid}: {e}")
                if msg_id:
                    handled_msg_ids.append(msg_id)
                    handled_msg_id_set.add(msg_id)
        elif body.startswith("token:"):
            # Relay fallback for FCM token (re-)registration when the phone
            # isn't on the tailnet at install/token-rotation time -- see
            # RegisterTokenWorker.kt. Extract from raw_body, not the
            # lowercased body: FCM tokens are case-sensitive and commonly
            # contain their own literal colon (classic Instance ID format,
            # e.g. "dXXXX:APA91b..."), so this only ever splits on the
            # FIRST colon, same as the complete: handler above.
            new_token = raw_body.split(":", 1)[1].strip()
            if not fcm.register_token(new_token, local_kv=local_kv):
                print("[ingest] token signal had a malformed/missing token, skipping")
        elif body.startswith("jobsearch:"):
            # Nightly summary from bripe-job-search (jobsearch/notify.py::push_lifeops).
            # A bad payload is dropped so it can't break the other signals.
            try:
                payload = json.loads(raw_body.split(":", 1)[1])
            except ValueError:
                payload = None
            if isinstance(payload, dict):
                history.append("job_search_update", ts=ts, source="ntfy", meta=payload)
            else:
                print("[ingest] malformed jobsearch signal, skipping")
        elif body.startswith("ack:"):
            # Phone confirming it successfully persisted a pushed briefing/
            # next-tasks payload -- see fcm.py's _send and push_next_tasks
            # below. Both msg_type and the version hash are always
            # lowercase, so parsing from the lowercased `body` is fine here
            # (unlike token:/complete:, which need case preserved).
            parts = body.split(":", 2)
            if len(parts) == 3:
                _, msg_type, version = parts
                _mark_push_acked(msg_type, version, state=state)
            else:
                print("[ingest] malformed ack signal, skipping")
    st["handled_ntfy_msg_ids"] = handled_msg_ids[-1000:]
    frm = _utc_iso(14)
    try:
        comp = fs.list_items(itemType="task", completed=True, modifiedAfter=frm).get("items", [])
    except Exception:
        comp = []
    for t in comp:
        key = f"{t['id']}@{t.get('lastModified','')}"
        if key in logged:
            continue
        act = _classify(t.get("title"), t.get("notes"), social=social)
        if act:
            history.append(act, ts=(t.get("lastModified") or "")[:19], source="flowsavvy",
                           meta={"id": t["id"]})
        logged_ids.append(key)
        logged.add(key)
    st["logged_ids"] = logged_ids[-1000:]
    state.save_json_atomic(sp, st)
    ntfy_inbox.done("ingest", signals, state=state)

def push_next_tasks(fs, now, args, *, history, state, notifier):
    """Pushes a fresh next-tasks + today's-events snapshot via FCM -- the
    Tailscale-independent counterpart to the widget's periodic direct pull
    of /api/next-tasks (NextTasksRefreshWorker.kt), which stays in place
    unchanged as a self-heal fallback for the rare case a push is dropped
    AND never acked. Skipped on the signal tier (~2 min, phone-tap catchup
    only): tick (~10 min) is plenty fresh for a task list, and signal
    firing this too would be 5x the FCM sends for no real freshness gain."""
    if args == ["signal"]:
        return
    schedule_items = gather._upcoming_schedule(fs, now)
    tasks = gather.next_tasks_input(fs, now, 8, schedule_items=schedule_items)
    events = gather.today_events_input(fs, now, schedule_items=schedule_items)
    gym_ring = gather.gym_ring_now(fs, now, history=history, state=state)
    snapshot = {"tasks": tasks, "events": events, "gym_ring": gym_ring}
    _push_with_ack("next_tasks", snapshot,
                   lambda version: notifier.push_next_tasks(tasks, events, gym_ring, version),
                   state=state)

DOMAIN_NAMES = ("gym", "ynab", "chore", "catchup", "homework", "spend", "social", "meal",
                "digest", "briefing", "deadlines", "cashflow", "jobsearch")


def bind_domains(*, history, state, notifier, ntfy, weather, llm, touch, all_events,
                 llm_settings, ynab_policy, calendars,
                 social, spend, coursework, sleep, placement, routine_events, jobsearch_settings):
    """name -> ``run(fs, budget, now)``. Each entry lists exactly the collaborators
    and settings that domain's ``run_*`` takes (and nothing it doesn't), so the
    wiring is the one place to read what each domain depends on. Called once per
    run by ``run_cycle`` with what the composition root built; the settings
    values (`llm_settings` ... `routine_events`, see lifeops.settings) are bound
    here to the readers and domains that use them."""
    p = functools.partial
    homework_input = p(gather.homework_input, coursework=coursework)
    gym_input = p(gather.gym_input, calendars=calendars, social=social, coursework=coursework,
                  sleep=sleep)
    spend_input = p(gather.spend_input, all_events=all_events, calendars=calendars, social=social,
                    spend=spend)
    social_input = p(gather.social_input, all_events=all_events, calendars=calendars, social=social)
    job_search_input = p(gather.job_search_input, history=history)
    llm_if_keyed = llm if llm_settings.available else None
    return {
        "gym":       p(household.run_gym, history=history, state=state, notifier=notifier, touch=touch,
                       gym_input=gym_input, placement=placement),
        "ynab":      p(finance.run_ynab, notifier=notifier, llm=llm_if_keyed,
                       policy=HoldPolicy(ynab_policy.no_assign, ynab_policy.review_milli),
                       cover_order=ynab_policy.cover_order),
        "chore":     p(household.run_chore, state=state, touch=touch),
        "catchup":   p(planning.run_catchup, state=state, notifier=notifier, ntfy=ntfy),
        "homework":  p(planning.run_homework, notifier=notifier, homework_input=homework_input),
        "spend":     p(finance.run_spend, notifier=notifier, spend_input=spend_input),
        "social":    p(social_domain.run_social, history=history, state=state, notifier=notifier,
                       touch=touch, social_input=social_input, social=social, placement=placement),
        "meal":      p(household.run_meal, history=history, state=state, notifier=notifier, ntfy=ntfy,
                       touch=touch, placement=placement),
        "digest":    p(planning.run_digest, history=history, state=state, notifier=notifier,
                       llm=llm_if_keyed),
        "briefing":  p(planning.run_briefing, history=history, state=state, notifier=notifier,
                       weather=weather, homework_input=homework_input,
                       deadline_input=gather.deadline_input, spend_input=spend_input,
                       social_input=social_input, upcoming_schedule=gather._upcoming_schedule,
                       routine_events=routine_events, job_search_input=job_search_input),
        "deadlines": p(planning.run_deadlines, notifier=notifier, deadline_input=gather.deadline_input),
        "cashflow":  p(finance.run_cashflow, state=state, spend_input=spend_input),
        "jobsearch": p(jobsearch.run_jobsearch, state=state, touch=touch, settings=jobsearch_settings,
                       job_search_input=job_search_input),
    }

# Tiers are keyed by latency need, not just cost. ingest() runs before every tier
# (so phone signals + completions are recorded each cycle no matter which fires).
TIERS = {
    # signal: the interactive path — a phone tap ("catchup") should re-pack the
    # day in ~2 min, not wait for the 10-min tick. register_task.ps1 fires this
    # every 2 minutes; it must stay a real key here or that scheduled task
    # silently becomes a no-op (ingest-only, catchup never dispatches).
    "signal": ["catchup"],
    # tick (~10 min): gym lives here so a slot blocked mid-day gets re-planned
    # the same day (engine only writes on real change, so frequent runs don't
    # churn the calendar); meal lives here so a "Have leftovers — skip" tap is
    # honored within minutes instead of at tomorrow's 7:10am (its weekly-create
    # path checks due-ness locally first, so most ticks are a no-op read).
    # spend is NOT here — it only ever alerts once/day (10-min
    # YNAB+FlowSavvy fetches were 143 wasted round-trips/day).
    "tick":  ["catchup", "meal", "gym"],
    # briefing runs in the daily tier; alert_once dedups so the first daily run
    # of the day (the morning one) sends it and later runs are no-ops. It reads
    # homework/spend/gym state the other daily domains refresh, so it's ordered
    # last to brief on the freshest numbers.
    "daily": ["ynab", "homework", "social", "chore", "meal", "spend", "digest",
              "jobsearch", "deadlines", "cashflow", "briefing"],
}

def _selected_domains(args, enabled):
    """Expand tier/domain arguments once, preserving order and rejecting typos."""
    selected = []
    explicit = {a for a in args if a in DOMAIN_NAMES}
    unknown = [a for a in args if a not in TIERS and a not in DOMAIN_NAMES]
    for arg in args:
        if arg in unknown:
            continue
        for name in TIERS.get(arg, [arg]):
            if name not in selected and (name in explicit or enabled.get(name, True)):
                selected.append(name)
    return selected, unknown

def _capture(fn, *args, **kwargs):
    """Run fn with stdout captured so its one-line summaries survive pythonw
    (where prints are silently discarded). Echoes to a real console if any."""
    buf = io.StringIO()
    try:
        with contextlib.redirect_stdout(buf):
            fn(*args, **kwargs)
    finally:
        txt = buf.getvalue()
        if sys.__stdout__:
            try:
                sys.__stdout__.write(txt); sys.__stdout__.flush()
            except Exception:
                pass
    return txt.strip()

RUNS_LOG_MAX_ROWS = 2000   # trim to the newest N runs every call -- cheap as a DELETE, unlike the old byte-size rewrite-whole-file check

def _append_run_log(rec, state):
    """Durable per-run audit trail: what each domain actually did every cycle."""
    p = state.logs_path("runs.jsonl")
    try:
        state.append_line(p, json.dumps(rec))
        state.trim_log(p, keep_newest=RUNS_LOG_MAX_ROWS)
    except Exception:
        pass

def _backup_state_db(state_db_path, backup):
    """Copies private/logs/state.db out to `backup.dir` (BackupSettings; a
    OneDrive folder by default) as a timestamped snapshot, then prunes to
    the newest `backup.keep` snapshots. Replaces the old git
    auto-commit-to-the-private-submodule sync: a single binary state.db
    doesn't diff/compact in git the way many small JSON files' appends did,
    so backup moved out-of-git per the user's own call (2026-07-28) rather
    than accepting ever-growing opaque-diff commits.

    Uses sqlite3's built-in online-backup API (Connection.backup), not a
    raw file copy -- safe to call against a live WAL-mode DB that web.py's
    long-running server process may be reading/writing concurrently, unlike
    copying the file directly which could grab a torn snapshot mid-write.

    Best-effort and daily-tier only (called once/day, not every run): this
    is a full snapshot, not an incremental diff, so it doesn't need
    every-run cadence the way the state writes themselves do.
    """
    src_path = state_db_path
    if not os.path.exists(src_path):
        return
    try:
        import sqlite3
        os.makedirs(backup.dir, exist_ok=True)
        stamp = datetime.datetime.now().strftime("%Y%m%dT%H%M%S")
        dest_path = os.path.join(backup.dir, f"state-{stamp}.db")
        src = sqlite3.connect(src_path)
        dest = sqlite3.connect(dest_path)
        try:
            src.backup(dest)
        finally:
            dest.close()
            src.close()
        snapshots = sorted(
            f for f in os.listdir(backup.dir)
            if f.startswith("state-") and f.endswith(".db")
        )
        for stale in snapshots[:-backup.keep]:
            try:
                os.remove(os.path.join(backup.dir, stale))
            except OSError:
                pass
    except Exception as e:
        print(f"[backup] state.db snapshot failed: {e}")

def main():
    """Composition root for the scheduled run: builds the workspace, the run
    lock and each narrow persistence adapter once, then wires them down."""
    workspace = Workspace.default()
    run_lock = lock.RunLock(workspace.lock_path)
    try:
        run_lock.acquire()
    except lock.Locked:
        print("another LifeOps run is active — skipping this cycle")
        return
    try:
        _run(workspace, config.load_env())
    finally:
        run_lock.release()

def _run(workspace, env):
    """Builds every adapter and every settings value once from `env` (the mapping
    ``config.load_env`` returns) and hands each its own, down to ``run_cycle``."""
    flowsavvy_settings = config.load_flowsavvy_settings(env)
    ynab_settings = config.load_ynab_settings(env)
    llm_settings = config.load_llm_settings(env)
    ntfy_settings = config.load_ntfy_settings(env)
    fcm_settings = config.load_fcm_settings(env)
    weather_settings = config.load_weather_settings(env)
    social = config.load_social_settings(env)
    backup_settings = config.load_backup_settings(env)
    heartbeat_settings = config.load_heartbeat_settings(env)
    state_db = Database(workspace.state_db_path)
    history = History(state_db)
    state = StateStore(state_db, workspace.private_logs_dir)
    kv = KeyValue(state_db)
    local_kv = KeyValue(Database(workspace.local_db_path))
    budget = ynab_adapter.RestBudgetGateway(rest_client.YNAB(ynab_settings))
    ntfy_client = ntfy.Ntfy(requests, ntfy_settings)
    notifier = notify.Notifier(ntfy=ntfy_client,
                               fcm=fcm.Fcm(local_kv=local_kv,
                                           transport=fcm.FirebaseTransport(fcm_settings),
                                           settings=fcm_settings),
                               kv=kv)
    weather = weather_client.Weather(
        get_json=functools.partial(weather_client.fetch_json, user_agent=weather_settings.user_agent),
        local_kv=local_kv, settings=weather_settings)
    llm = Llm(state, new_client=functools.partial(llm_module.new_anthropic_client, llm_settings),
              model=llm_settings.model)
    bind = functools.partial(
        bind_domains, history=history, state=state, notifier=notifier, ntfy=ntfy_client,
        weather=weather, llm=llm,
        llm_settings=llm_settings, ynab_policy=config.load_ynab_policy_settings(env),
        calendars=config.load_calendar_settings(env), social=social,
        spend=config.load_spend_settings(env), coursework=config.load_coursework_settings(env),
        sleep=config.load_sleep_settings(env), placement=config.load_placement_settings(env),
        routine_events=config.load_routine_event_settings(env),
        jobsearch_settings=config.load_jobsearch_settings(env))
    run_cycle(new_flowsavvy_factory(flowsavvy_settings)(), budget, sys.argv[1:],
              history=history, state=state, local_kv=local_kv, notifier=notifier, ntfy=ntfy_client,
              social=social, bind_domains=bind,
              panel_health=functools.partial(check_panel_health, state=state, notifier=notifier,
                                             http=requests),
              heartbeat=functools.partial(_heartbeat, heartbeat_settings),
              backup=functools.partial(_backup_state_db, workspace.state_db_path, backup_settings))

def run_cycle(fs, budget, argv, *, history, state, local_kv, notifier, ntfy, social, bind_domains,
              panel_health, heartbeat, backup):
    """One run: ingest, the watchdog (`panel_health(now)`), the selected
    domains, ONE recalculate if any of them changed the schedule, the widget
    push, `heartbeat(ok)` and, on the daily tier, `backup()`. The per-run
    schedule-change flag and all-events cache are built here and handed to
    `bind_domains(touch=, all_events=)`, which returns the name -> run table."""
    now = datetime.datetime.now()
    schedule = ScheduleChange()
    all_events = gather.AllEventsCache()
    errors = {}
    hp = state.logs_path("last_run.json")

    # resume-gap detection: if we'd been down a while, say so on the way back up
    try:
        prev = datetime.datetime.fromisoformat(state.load_json(hp)["ts"])
        gap_h = (now - prev).total_seconds() / 3600
        if gap_h > 6:
            notifier.alert_once("gap:" + now.date().isoformat(),
                                f"⚠️ LifeOps was down ~{gap_h:.0f}h (now back).", "high")
    except Exception:
        pass

    details = {}
    try:                              # always update the completion history first
        details["ingest"] = _capture(ingest, fs, now, history=history, state=state,
                                     local_kv=local_kv, ntfy=ntfy, social=social)
    except Exception as e:
        errors["ingest"] = str(e); details["ingest"] = f"ERROR: {e}"
        print(f"[ingest] ERROR: {e}")

    try:                              # watchdog: is the web panel itself alive?
        details["panel_health"] = _capture(panel_health, now)
    except Exception as e:
        errors["panel_health"] = str(e); details["panel_health"] = f"ERROR: {e}"
        print(f"[panel_health] ERROR: {e}")

    args = argv or ["tick"]

    enabled = state.load_json(state.logs_path("domains.json"), default={})
    names, unknown = _selected_domains(args, enabled)
    if unknown:
        errors["dispatch"] = "unknown domain/tier: " + ", ".join(unknown)
        details["dispatch"] = "ERROR: " + errors["dispatch"]
    domains = bind_domains(touch=schedule.touch, all_events=all_events)
    for name in names:
        fn = domains.get(name)
        if not fn:
            continue
        try:
            details[name] = _capture(fn, fs, budget, now)
        except Exception as e:
            errors[name] = str(e); details[name] = f"ERROR: {e}"
            print(f"[{name}] ERROR: {e}")

    if schedule.changed:               # ONE recalc per run, only if something changed
        try: fs.recalculate()
        except Exception as e: errors["recalculate"] = str(e)

    try:                              # keep the widget fresh without Tailscale --
        # AFTER domain dispatch + recalculate, not before, so a task this
        # same tick's domains just created/rescheduled/completed is
        # reflected in what actually gets pushed, instead of pushing a
        # snapshot that's already stale the moment it's sent.
        details["push_next_tasks"] = _capture(push_next_tasks, fs, now, args,
                                              history=history, state=state, notifier=notifier)
    except Exception as e:
        errors["push_next_tasks"] = str(e); details["push_next_tasks"] = f"ERROR: {e}"
        print(f"[push_next_tasks] ERROR: {e}")

    if errors:                        # fail loud — never silent
        try:
            notifier.alert_once("health:" + now.date().isoformat(),
                                "⚠️ LifeOps errors — " + "; ".join(f"{k}: {v[:40]}" for k, v in errors.items()),
                                "high")
        except Exception as e:
            # A notification outage must not prevent the heartbeat and durable
            # run logs from recording the original failure.
            errors["health_alert"] = str(e)
    heartbeat(not errors)
    rec = {"ts": now.isoformat(timespec="seconds"), "args": argv,
           "ran": names, "errors": errors, "details": details}
    state.save_json_atomic(hp, rec)
    _append_run_log(rec, state)
    if "daily" in args:
        backup()

if __name__ == "__main__":
    main()
