"""Canvas → FlowSavvy task templating: classification, duration/splitting
rules, and task-kwargs construction for assignments and readings.

Pure decision logic, no I/O.
"""
import datetime
import re

from .canvas_dedup import _assignment_source_id, _reading_source_id

DAY = datetime.timedelta(days=1)

# Canvas itself names multi-module assignments with a leading module-range
# tag ("M01-M03: Problem Set 1", "M09-M12: ... Final Proposal"). Blindly
# prepending "M{mod_num:02d}: " on top produced nonsense like
# "M01: M01-M03: Problem Set 1" — skip the prepend whenever the name/
# display_name already carries its own module (-range) prefix.
_MOD_PREFIX_RE = re.compile(r"^M\d{1,2}(?:\s*-\s*M?\d{1,2})?\s*:", re.I)


# ── assignment classification ──────────────────────────────────────────────────

def classify(name, submission_types=None, points_possible=None):
    n = name.lower()
    st = " ".join(submission_types or []).lower()
    # A 0-point item submitted through an external tool (an embedded
    # publisher quiz platform, a practice check) is almost always a quick,
    # ungraded practice check, not real deliverable work -- without this,
    # one with no due date (phase-spreading/content-aware labeling both
    # require a real deadline to anchor to -- see split_assignment) fell all
    # the way through to the generic "assignment" atype's 260min no-due
    # fallback, wildly overestimating a task that's often genuinely just a
    # few minutes (confirmed on real data: "Skills Check", 0 points,
    # submission_types=["external_tool"], empty description). Both signals
    # required together, not either alone, since a real 0-point draft/
    # formative-feedback submission through some other tool shouldn't be
    # swept in just for being worth 0 points.
    if points_possible == 0 and "external_tool" in st:
        return "quick_check"
    if ("reply" in n or "replies" in n            # Canvas: "Required Replies (1)"
            or "response to peer" in n or "peer response" in n):
        return "reply"
    if "discussion" in n or "discussion_topic" in st:
        return "discussion"
    if "prospectus" in n or "proposal" in n:
        return "prospectus"
    if "final paper" in n or ("final" in n and "paper" in n):
        return "final_paper"
    if "final project" in n or ("final" in n and "project" in n):
        return "final_project"
    if "paper" in n or "response paper" in n or "essay" in n:
        return "paper"
    if "presentation" in n or "share-out" in n or "share out" in n:
        return "presentation"
    if "lab" in n or "homework" in n or ("assignment" in n and "reading" not in n):
        return "lab"
    return "assignment"


# ── duration + splitting rules ────────────────────────────────────────────────

def _spread(final_due, gaps_before, today=None):
    """Intermediate due dates given days-before-final gaps, plus the final due.
    gaps_before = [days_before_for_phase_1, ..., days_before_for_second_to_last]
    final_due is a datetime.date. Intermediates are clamped to `today` so a
    close deadline never emits phases that are already overdue at creation —
    but clamping each date to `today` INDEPENDENTLY would collapse several
    dependency-chained phases onto the identical due date (impossible to
    actually sequence: each phase is blockedBy the previous one, so "due
    today, due today, due today" for three chained tasks leaves zero time
    between them). Instead each phase is clamped to be at least one day after
    the previous (already-clamped) phase, so relative ordering survives a
    late sync; only once phases run out of room before the real deadline do
    they legitimately collapse onto that final date — there's no more
    calendar left to spread across.
    """
    if today is not None and final_due < today:
        # The real deadline has already passed (late sync — lifeops was down,
        # or the assignment was already overdue when unlocked). min(d, final_due)
        # below would otherwise override every max(d, floor) clamp and collapse
        # every phase onto that past date, recreating the exact "born overdue"
        # bug this clamping exists to prevent. There's no calendar left to
        # spread across at all — put every phase on today; final_due itself
        # stays truthful (it's genuinely overdue, no point hiding that).
        return [today] * len(gaps_before) + [final_due]
    dates = []
    floor = today
    for d in [final_due - datetime.timedelta(days=g) for g in gaps_before]:
        if floor is not None:
            d = max(d, floor)
            d = min(d, final_due)   # never push a phase past the real deadline
            floor = d + DAY
        dates.append(d)
    return dates + [final_due]


# fallback durations for assignments Canvas gives us no due date for (unsplit)
_NO_DUE_DURATION = {"reply": 40, "discussion": 75, "prospectus": 180, "paper": 195,
                    "final_paper": 480, "final_project": 260, "lab": 260,
                    "assignment": 260, "presentation": 105, "quick_check": 25}

# Default phase names per atype -- used whenever a caller doesn't supply
# content-aware `phase_labels` (see split_assignment), or supplies the wrong
# count. Order matters: it's the chronological/dependency-chain order.
_DEFAULT_PHASE_NAMES = {
    "discussion":     ["Research", "Write Post"],
    "prospectus":     ["Outline", "Draft"],
    "paper":          ["Outline & Notes", "Draft", "Revise"],
    "final_paper":    ["Incorporate Feedback", "Rewrite & Expand", "Polish & Citations", "Proofread & Submit"],
    "final_project":  ["Setup & Data Exploration", "Analysis & Visualization", "Write-Up"],
    "lab":            ["Setup & Data Exploration", "Analysis & Visualization", "Write-Up"],
    "assignment":     ["Setup & Data Exploration", "Analysis & Visualization", "Write-Up"],
}


def phase_count_for(name, atype, due_date):
    """How many phases split_assignment will emit for this (name, atype,
    due_date) -- a pure lookup, safe for callers (e.g. the runner, before
    it decides whether to bother requesting LLM-authored phase_labels) to
    call without duplicating split_assignment's own branching."""
    if due_date is None:
        return 1
    if atype == "discussion":
        return 2 if any(w in name.lower() for w in
                        ("data", "find", "identify", "research", "collect")) else 1
    return len(_DEFAULT_PHASE_NAMES.get(atype, ()))  or 1


def split_assignment(mod_num, name, atype, due_date, unlock_date, readings_due, today,
                      assignment_id=None, display_name=None, phase_labels=None):
    """Return list of task kwargs dicts for a single assignment.

    due_date, unlock_date, readings_due: datetime.date or None
    readings_due: no longer used to gate this assignment's own start (see the
    `start` assignment below) -- kept in the signature for call-site
    compatibility with canvas_engine.plan, which still needs it to gate
    reading_task()'s own start. Assignment phases gate on unlock_date alone
    now: readings_due is derived from due_date - 2 days, so whenever this
    assignment is the earliest-due thing in its own module, gating its start
    on readings_due squeezed a multi-phase spread (meant to spread across
    the whole unlock-to-due window) into just the last 2 days before it was
    due -- confirmed on real data (a 3-phase "Problem Set 1").
    assignment_id: Canvas assignment id, when known — every phase task
    returned carries a `_source_id` tag (plus `_phase_index`/`_phase_total`
    when split into more than one phase) so the runner can stamp a
    `[canvas-ref: assignment:<id>]` marker into its notes at creation.
    display_name: shortened name to use in the task TITLE tag, when the raw
    `name` is too long for a task-list title (see runner._display_name — an
    LLM-abbreviated name, e.g. "Policing Paper" for "Predictive Policing Case
    Study/Evaluation Paper"). `name` itself is still used for classification/
    the "data smell" heuristic below, since a shortened name can drop the
    keywords those look for. Defaults to `name` when omitted.
    phase_labels: content-aware phases (e.g. from
    llm.propose_assignment_phases, reading the assignment's actual Canvas
    description/linked files) to use INSTEAD of the generic per-atype
    defaults in _DEFAULT_PHASE_NAMES — a list of {"name", "minutes"} dicts,
    e.g. [{"name": "Calculate Descriptive Statistics", "minutes": 70}, ...],
    with `minutes` a REAL estimate from the actual question count/complexity
    rather than a fixed per-atype guess. Used only when its length matches
    the phase count this atype/due_date combination actually produces (see
    phase_count_for) and every entry has a usable name + positive minutes;
    otherwise silently falls back to the generic names AND generic fixed
    durations so a stale/malformed/absent label set never breaks scheduling.
    """
    # The module number/range used to be glued onto the TITLE ("M01: Thing",
    # or "M01: M01-M03: Thing" before that double-prefix fix) -- moved into
    # the notes instead, as a plain "Module: ..." line, so the title itself
    # stays just the assignment name + phase. Canvas's own module-range name
    # (e.g. "M01-M03: Problem Set 1") is more informative than the single
    # module that happened to trigger this sync, so prefer it when present.
    label = display_name or name
    prefix_match = _MOD_PREFIX_RE.match(label.strip())
    if prefix_match:
        tag = label.strip()[prefix_match.end():].strip()
        module_note = f"Module: {prefix_match.group(0).rstrip(':').strip()}"
    else:
        tag = label
        module_note = f"Module: M{mod_num:02d}"
    start = unlock_date
    # _spread's own floor (below) must be at least `start`, not bare `today`
    # -- when `start` is later than today, flooring the spread at `today`
    # alone could compute earlier intermediate due dates than phase 1 is
    # even allowed to start at (phase 1 born already overdue, with
    # dependency-chained phase 2/3 starting before phase 1 does).
    spread_floor = max(today, start)
    prio  = "high" if due_date and (due_date - today).days <= 3 else "normal"
    source_id = _assignment_source_id(assignment_id)

    def _task(title, duration, due, can_start, dep_title=None, covers=None):
        notes = f"{module_note}\nCovers: {covers}" if covers else module_note
        t = {
            "title":               title,
            "durationMinutes":     duration,
            "minLengthMinutes":    min(duration, 45),
            "dueDateTime":         f"{due.isoformat()}T23:59:00" if due else None,
            "canBeStartedAt":      f"{can_start.isoformat()}T08:00:00",
            "priority":            prio,
            "notes":               notes,
            "_dep_title":          dep_title,   # resolved to id by runner
        }
        return {k: v for k, v in t.items() if v is not None}

    def _names_and_durations(for_atype, count, default_durations):
        """(names, durations, covers) from `phase_labels` when it's a usable
        override for this many phases -- content-aware names, REAL per-phase
        minutes estimated from the assignment's actual question count/
        complexity, AND exactly which numbered question(s)/section(s) each
        phase covers (e.g. "Questions 1.1-1.5") so a phase is genuinely
        actionable without re-reading the whole assignment to find its
        boundaries -- else the generic per-atype default names paired with
        the generic fixed durations and no coverage info (there's nothing
        content-aware to reference). A stale/malformed/absent label set
        (e.g. the LLM call failed, or was cached against a different phase
        count) must never break scheduling, so ANY validation failure falls
        back to the fully generic set."""
        if (phase_labels and len(phase_labels) == count
                and all(isinstance(p, dict) and isinstance(p.get("name"), str) and p["name"].strip()
                        and isinstance(p.get("minutes"), (int, float)) and p["minutes"] > 0
                        for p in phase_labels)):
            names = [p["name"].strip() for p in phase_labels]
            durations = [max(15, int(round(p["minutes"]))) for p in phase_labels]
            covers = [p.get("covers", "").strip() or None for p in phase_labels]
            return names, durations, covers
        return _DEFAULT_PHASE_NAMES.get(for_atype, []), default_durations, [None] * count

    def _chain(durations, dates, names, covers=None):
        """Build len(durations) dependency-chained tasks: phase i is
        blockedBy phase i-1, and can start once phase i-1's own due date
        (dates[i-1]) has passed -- phase 0 starts at `start`."""
        covers = covers or [None] * len(durations)
        tasks = []
        prev_title = None
        for i, (dur, due, nm, cov) in enumerate(zip(durations, dates, names, covers)):
            can_start = start if i == 0 else dates[i - 1]
            title = f"{tag} — {nm}"
            tasks.append(_task(title, dur, due, can_start, dep_title=prev_title, covers=cov))
            prev_title = title
        return tasks

    # No due date from Canvas → phase spreading has nothing to anchor on.
    # Emit ONE unsplit task with no deadline instead of crashing in _spread.
    if due_date is None:
        phases = [_task(tag, _NO_DUE_DURATION.get(atype, 60), None, start)]

    elif atype == "reply":
        phases = [_task(tag, 40, due_date, start)]

    elif atype == "quick_check":
        # 0-point external-tool item (a practice/skills check) -- always a
        # single short task, never split/content-aware-phased even with a
        # real due date, since there's no substantive multi-step work here.
        phases = [_task(tag, 25, due_date, start)]

    elif atype == "discussion":
        # check if it smells like it needs data work first
        if any(w in name.lower() for w in ("data", "find", "identify", "research", "collect")):
            dates = _spread(due_date, [3, 0], spread_floor)
            names, durations, covers = _names_and_durations("discussion", 2, [55, 65])
            phases = _chain(durations, dates, names, covers)
        else:
            phases = [_task(tag, 75, due_date, start)]

    elif atype == "prospectus":
        dates = _spread(due_date, [5, 0], spread_floor)
        names, durations, covers = _names_and_durations("prospectus", 2, [60, 120])
        phases = _chain(durations, dates, names, covers)

    elif atype == "paper":
        dates = _spread(due_date, [7, 3, 0], spread_floor)
        names, durations, covers = _names_and_durations("paper", 3, [45, 110, 40])
        phases = _chain(durations, dates, names, covers)

    elif atype == "final_paper":
        # 4 phases → 4 gaps; last gap 0 so the final phase lands ON the deadline
        dates = _spread(due_date, [14, 9, 5, 0], spread_floor)
        names, durations, covers = _names_and_durations("final_paper", 4, [120, 150, 120, 90])
        phases = _chain(durations, dates, names, covers)

    elif atype in ("final_project", "lab", "assignment"):
        dates = _spread(due_date, [7, 3, 0], spread_floor)
        names, durations, covers = _names_and_durations(atype, 3, [80, 105, 75])
        phases = _chain(durations, dates, names, covers)

    elif atype == "presentation":
        phases = [_task(tag, 105, due_date, start)]

    else:
        phases = [_task(tag, 60, due_date, start)]

    if source_id:
        total = len(phases)
        for i, phase in enumerate(phases, start=1):
            # A shared assignment-level source_id across phases would make
            # plan()'s exact-id dedup treat every phase after the first as
            # "already seen" the moment the first phase is created within the
            # SAME planning run -- silently collapsing e.g. a 3-phase
            # assignment down to just "Setup & Data Exploration", never
            # creating "Analysis & Visualization"/"Write-Up" at all. Scope the
            # id to the phase when there's more than one, so phases of one
            # assignment can never collide with each other; the same phase
            # re-encountered across repeat module occurrences (or future
            # runs) still shares one id and correctly dedups.
            phase["_source_id"] = f"{source_id}:phase:{i}" if total > 1 else source_id
            if total > 1:
                phase["_phase_index"] = i
                phase["_phase_total"] = total
    return phases


# ── reading tasks ──────────────────────────────────────────────────────────────

_READING_DURATION = {
    "article":       25,
    "blog":          25,
    "chapter":       45,
    "accessible_chapter": 30,
    "tutorial":      50,
    "documentation": 55,
    "book":         240,
}

def reading_task(mod_num, author, title, rtype, unlock_date, due_date, today, locator=None,
                 book_title=None, url=None, dep_title=None):
    """dep_title: title of a reading task this one shouldn't be started before
    (see canvas_engine.plan(), which chains the FIRST reading of each module
    to the LAST reading of the previous module) -- without it, two readings
    with no due-date gating (e.g. every module already unlocked on a first
    sync) are equally schedulable in any order, including module 8's reading
    before module 6's."""
    duration = _READING_DURATION.get(rtype, 35)
    prio = "high" if due_date and (due_date - today).days <= 3 else "normal"
    short_author = author.split(",")[0].strip() if author else "Source"
    short_title  = title[:50] if title else "reading"
    t = {
        "title":           f"Read {short_author}, {short_title}",
        "durationMinutes": duration,
        "minLengthMinutes": min(duration, 20),
        "dueDateTime":     f"{due_date.isoformat()}T23:59:00" if due_date else None,
        "canBeStartedAt":  f"{unlock_date.isoformat()}T08:00:00",
        "priority":        prio,
        "_dep_title":      dep_title,
        "_source_id":      _reading_source_id(mod_num, author, title),
    }
    # Full citation in notes — the title alone is truncated to 50 chars and
    # never carries author/book/locator/type, so it's not enough on its own
    # to find and confirm the actual source. `book_title` is the containing
    # book when `title` is just a chapter/excerpt name (e.g. `title`="Ch. 3:
    # Predictive Policing", `book_title`="Policing the Planet") — omitted
    # when the reading itself IS the whole book/article.
    citation_bits = [title or "reading"]
    if author:
        citation_bits.append(f"by {author}")
    if book_title and isinstance(book_title, str) and book_title != title:
        citation_bits.append(f"in {book_title}")
    if locator and isinstance(locator, str):
        citation_bits.append(locator)
    citation = " — ".join(citation_bits)
    # Module number moved here rather than glued onto the title (see
    # split_assignment's identical move) so the title stays just the citation.
    notes_lines = [f"Module: M{mod_num:02d}", citation, f"Type: {rtype}"]
    if url and isinstance(url, str):
        notes_lines.append(f"Link: {url}")
    # A manual "- [ ] Downloaded" line — a plain markdown checkbox the user
    # can check off in the FlowSavvy notes once the source is actually pulled
    # down locally, since Canvas readings often need to be found/downloaded
    # separately from the task itself.
    notes_lines.append("")
    notes_lines.append("- [ ] Downloaded")
    t["notes"] = "\n".join(notes_lines)
    return t
