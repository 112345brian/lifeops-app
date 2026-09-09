"""Canvas → FlowSavvy task planner.

Pure decision logic: no I/O, no API calls. Given structured module data
(assignments + readings), returns FlowSavvy task specs ready to POST.

The dedup/matching logic lives in canvas_dedup.py and the per-task
templating (classification, duration/splitting, task-kwargs construction)
lives in canvas_tasks.py; this module re-exports both so existing callers
(`canvas_engine.plan`, `canvas_engine.classify`, etc.) keep working, and
holds only the top-level plan() orchestration plus the small Canvas-name
parsing helpers (module_number, _parse_date) that plan() itself needs.
"""
import re
import datetime
from zoneinfo import ZoneInfo

from .. import config

from .canvas_dedup import (  # noqa: F401 — re-exported for existing callers
    REF_MARKER_RE,
    _normalize_title,
    _split_phase,
    _find_duplicate,
    extract_source_ids,
    _assignment_source_id,
    _reading_source_id,
    format_ref_note,
)
from .canvas_tasks import (  # noqa: F401 — re-exported for existing callers
    DAY,
    classify,
    _spread,
    _NO_DUE_DURATION,
    split_assignment,
    phase_count_for,
    _READING_DURATION,
    reading_task,
)


# ── top-level planner ─────────────────────────────────────────────────────────

def plan(modules_data, existing_titles, today, existing_source_ids=None):
    """
    modules_data: list of dicts — one per newly-unlocked module:
      {
        module_num:   int,
        unlock_date:  datetime.date,
        assignments:  [{"name", "due_at", "submission_types", ...}],
        readings:     [{"author", "title", "type", "estimated_minutes"}] or [],
      }
    existing_titles: set of task titles already in FlowSavvy.
    today: datetime.date
    existing_source_ids: set of `[canvas-ref: ...]` ids already stamped into
      live FlowSavvy task notes (see extract_source_ids) — an exact-match
      dedup key that short-circuits the fuzzy title check below it, since a
      resplit/reworded task with the same source id is still the same
      underlying Canvas assignment or reading.

    Returns: {
        creates: [task_kwargs],   # ready to pass to fs.create_task(**t) after removing _dep_title
        report:  str,
    }
    """
    creates = []
    report_lines = []
    skipped_dupes = []
    # `baseline_norms` is the pre-run FlowSavvy state (titles that already
    # existed before this call) -- fixed for the whole run, checked against
    # EVERY candidate (including id-tagged ones) so a task created before
    # [canvas-ref] tagging existed still gets recognized as a duplicate.
    # `run_norms` accumulates titles created THIS run, but only for
    # candidates with no confirmed source_id: an id-tagged candidate is
    # compared only against `baseline_norms`, never against `run_norms` --
    # otherwise two genuinely distinct, differently-id'd items (e.g. an
    # "Initial Proposal" and "Final Proposal" whose LLM-shortened display
    # names happen to collapse to near-identical text) would fuzzy-match
    # each other and one would be wrongly dropped, exactly backwards from
    # what exact-id dedup is supposed to guarantee.
    baseline_norms = {_normalize_title(t) for t in existing_titles}
    run_norms = set()
    seen_source_ids = set(existing_source_ids or ())

    # Process modules in module-number order so reading dependencies (below)
    # chain chronologically regardless of the order the caller happened to
    # hand modules_data in.
    modules_data = sorted(modules_data, key=lambda m: m.get("module_num") or 0)
    # The title of the last reading CREATED so far (across every module
    # processed, not just the current one) -- the next module's FIRST new
    # reading gets blockedBy this, so e.g. Module 8's reading can never be
    # scheduled before Module 6's even when Canvas gives no real unlock-date
    # gating between them (confirmed happens: a first sync mid-semester sees
    # every already-published module as equally "unlocked today"). Readings
    # WITHIN the same module are left unchained/parallel -- only cross-module
    # ordering is enforced. Persists across modules with zero new readings
    # (e.g. everything in that module already existed) so the chain never
    # silently breaks.
    prev_module_last_reading = None

    for mod in modules_data:
        num         = mod.get("module_num") or 0
        unlock      = mod.get("unlock_date") or today
        assignments = mod.get("assignments", [])
        readings    = mod.get("readings", [])

        # Readings are paced to the MODULE, not to whatever assignment happens
        # to cite them -- due when the NEXT module unlocks (Canvas's own,
        # course-specific cadence: weekly for some courses, some other
        # interval for others), so you read the material while you're
        # actually working through that module instead of it sitting
        # untouched until right before a problem set needs it (confirmed:
        # anchoring this on "earliest assignment due - 2 days" let module 1's
        # readings sit unclaimed for 3+ weeks, only due 2 days before its
        # problem set -- despite Canvas's own module structure making the
        # real 1-week pacing plainly visible). Falls back to a flat 7 days
        # after unlock only when Canvas doesn't expose a next-module unlock
        # date to read the real cadence from (e.g. this is the last module,
        # or the next one isn't published yet). Still capped at 2 days
        # before the earliest assignment due in this module, if any --
        # readings must never be due AFTER the work that depends on them.
        next_unlock = mod.get("next_unlock_date")
        readings_due = (next_unlock - DAY) if next_unlock else (unlock + 7 * DAY)
        readings_due = max(readings_due, unlock)   # never due before this module even unlocks
        asgn_dues = []
        for a in assignments:
            due = _parse_date(a.get("due_at"))
            if due:
                asgn_dues.append(due)
        earliest_due = min(asgn_dues) if asgn_dues else None
        if earliest_due:
            readings_due = min(readings_due, earliest_due - 2 * DAY)
        if readings_due < today:
            readings_due = today          # late sync: never emit pre-overdue readings

        mod_lines = []

        # readings
        first_new_reading = True   # only the first NEW reading this module gets the cross-module dep
        for r in readings:
            dep = prev_module_last_reading if first_new_reading else None
            t = reading_task(num, r.get("author",""), r.get("title",""),
                             r.get("type","article"), unlock, readings_due, today,
                             locator=r.get("locator"), book_title=r.get("book_title"),
                             url=r.get("url"), dep_title=dep)
            sid = t.get("_source_id")
            if sid in seen_source_ids:
                skipped_dupes.append(t["title"]); continue
            # sid is a best-effort content hash (Canvas gives readings no real
            # id), not authoritative like an assignment id -- still compare
            # against same-run titles too, as the real backstop against a
            # hash miss (e.g. non-byte-stable LLM re-extraction).
            compare_norms = baseline_norms if sid else (baseline_norms | run_norms)
            dup = _find_duplicate(t["title"], compare_norms)
            if dup is None:
                t["_module_num"] = num
                creates.append(t)
                if sid:
                    seen_source_ids.add(sid)
                else:
                    run_norms.add(_normalize_title(t["title"]))
                mod_lines.append(f"  + {t['title']} ({t['durationMinutes']}m)")
                first_new_reading = False
                prev_module_last_reading = t["title"]
            else:
                skipped_dupes.append(t["title"])

        # assignments
        for a in assignments:
            name  = a.get("name", "")
            atype = classify(name, a.get("submission_types", []), a.get("points_possible"))
            due   = _parse_date(a.get("due_at"))
            specs = split_assignment(num, name, atype, due, unlock, readings_due, today,
                                     assignment_id=a.get("id"),
                                     display_name=a.get("display_name"),
                                     phase_labels=a.get("_phase_labels"))
            for spec in specs:
                sid = spec.get("_source_id")
                if sid in seen_source_ids:
                    skipped_dupes.append(spec["title"]); continue
                # A Canvas assignment id is authoritative -- confirmed NOT a
                # duplicate of anything already seen (the check above) -- so
                # only compare it against the pre-run baseline (for backward
                # compat with tasks created before [canvas-ref] tagging
                # existed), never against OTHER id-tagged titles created this
                # same run. Without that split, two distinct assignments whose
                # LLM-shortened display names happen to collapse to
                # near-identical text (e.g. an "Initial Proposal" and a
                # "Final Proposal" both shortened to "... Proposal") get
                # fuzzy-merged despite having different, known-good ids --
                # exactly backwards from what exact-id dedup should guarantee.
                compare_norms = baseline_norms if sid else (baseline_norms | run_norms)
                dup = _find_duplicate(spec["title"], compare_norms)
                if dup is None:
                    spec["_module_num"] = num
                    creates.append(spec)
                    if sid:
                        seen_source_ids.add(sid)
                    else:
                        run_norms.add(_normalize_title(spec["title"]))
                    mod_lines.append(f"  + {spec['title']} ({spec['durationMinutes']}m)")
                else:
                    skipped_dupes.append(spec["title"])

        if mod_lines:
            report_lines.append(f"M{num:02d} (+{len(mod_lines)} tasks):")
            report_lines.extend(mod_lines)

    if skipped_dupes:
        report_lines.append(f"skipped {len(skipped_dupes)} duplicate(s):")
        report_lines.extend(f"  ~ {t}" for t in skipped_dupes)

    return {
        "creates":      creates,
        "report":       "\n".join(report_lines) if report_lines else "no new tasks",
    }


# Prefer a number immediately after "Module"/"Mod"/"M" (however the course
# names them) over the first digit ANYWHERE in the string — a name like
# "Week 3: Module 12" would otherwise mis-extract 3, not 12. The keyword is
# word-anchored (\b) so the "m" alternative matches a bare "M7" token but NOT
# the trailing "m" of "Midterm"/"Exam"/"Zoom"/"Problem" ("Midterm 1 - Module 9"
# must resolve to 9, not 1) — an un-anchored "m" silently mis-numbers modules.
_MODULE_NUM_RE = re.compile(r"\b(?:module|mod|m)\s*#?\s*(\d+)", re.I)


def module_number(name):
    """Extract a module number from a Canvas module name, or None.

    Falls back to the first digit anywhere only when no "Module N"/"M N"
    keyword token is present.
    """
    m = _MODULE_NUM_RE.search(name or "") or re.search(r"\d+", name or "")
    if not m:
        return None
    return int(m.group(1) if m.lastindex else m.group())


def _parse_date(dt_str, tz=None):
    """'2026-07-05T03:59:59Z' → datetime.date, or None.

    Canvas's due_at/unlock_at/published_at are all UTC. Taking the UTC
    calendar date directly (the old behavior) is silently wrong by a full
    day for any deadline that lands in the evening in the course's actual
    timezone -- which is nearly every course, since "11:59pm" local is far
    and away the most common deadline time (11:59pm Eastern on 9/27 is
    03:59 UTC on 9/28). Confirmed on real data: Canvas showed "Problem Set 1
    — Sep 27", but this synced it as due Sep 28. Converts to `tz` (defaults
    to config.TZ, the user's own timezone) before taking the date so it
    matches what the course's own module page actually displays.
    """
    if not dt_str:
        return None
    try:
        dt = datetime.datetime.fromisoformat(dt_str.replace("Z", "+00:00"))
        if dt.tzinfo is not None:
            dt = dt.astimezone(ZoneInfo(tz or config.TZ))
        return dt.date()
    except Exception:
        return None
