"""The ONLY place the LLM is used: bounded judgment calls.

Each function takes structured facts and returns a structured decision — never
free-roaming. Used for the genuinely subjective slivers (e.g. categorizing a
novel payee). Everything deterministic lives in the engines, not here.
"""
import json, time
from types import SimpleNamespace
from anthropic import Anthropic
from . import claude_plan, config, state_store

class _PlanMessages:
    """The one part of the Anthropic client used here, answered by the plan.
    The plan sets no reply length, so max_tokens is not passed on."""

    def create(self, model, max_tokens, messages):
        text, usage = claude_plan.complete(messages[0]["content"], model)
        return SimpleNamespace(
            content=[SimpleNamespace(text=text)],
            usage=SimpleNamespace(input_tokens=usage.get("input_tokens", 0),
                                  output_tokens=usage.get("output_tokens", 0)))


def available():
    """True when a call has something to pay for it."""
    return config.AI_BACKEND == "plan" or bool(config.ANTHROPIC_API_KEY)


_client = None
def _c():
    global _client
    if config.AI_BACKEND == "plan":
        return SimpleNamespace(messages=_PlanMessages())
    if _client is None:
        _client = Anthropic(
            api_key=config.ANTHROPIC_API_KEY,
            timeout=config.LLM_TIMEOUT_SECONDS,
            max_retries=config.LLM_MAX_RETRIES,
        )
    return _client


def _usage_log_file():
    return state_store.logs_path("llm_usage.jsonl")


def _log_usage(fn_name, model, msg):
    """Best-effort append-only record of token spend per call, so cost is
    at least visible after the fact somewhere on disk -- previously there
    was no record of how much any of this cost, ever. One JSON line per
    call rather than a single mutable file: append-only means a crash
    mid-write can't corrupt prior history the way a read-modify-write to
    one JSON object could."""
    try:
        usage = getattr(msg, "usage", None)
        if usage is None:
            return
        path = _usage_log_file()
        line = json.dumps({
            "ts": time.time(), "fn": fn_name, "model": model,
            "input_tokens": usage.input_tokens, "output_tokens": usage.output_tokens,
        })
        state_store.append_line(path, line)
    except Exception:
        pass  # cost visibility is a nice-to-have, never worth failing the actual call over


def categorize_unknown(payee, amount, category_names):
    """Pick the best category for a novel/ambiguous transaction, or None if
    even the model shouldn't guess. Returns a category name from the list or None."""
    prompt = (
        "You categorize one bank transaction for a personal budget. "
        f"Payee: {payee!r}. Amount: {amount:.2f}. "
        f"Allowed categories: {category_names}. "
        "Reply with ONLY a JSON object {\"category\": \"<one of the allowed names, "
        "or null if genuinely unclear>\"}. Do not invent categories."
    )
    msg = _c().messages.create(
        model=config.JUDGE_MODEL, max_tokens=100,
        messages=[{"role": "user", "content": prompt}],
    )
    _log_usage("categorize_unknown", config.JUDGE_MODEL, msg)
    try:
        txt = msg.content[0].text.strip()
        txt = txt[txt.find("{"): txt.rfind("}") + 1]
        cat = json.loads(txt).get("category")
        return cat if cat in category_names else None
    except Exception:
        return None

def extract_readings(page_text, module_num):
    """Parse a Canvas Readings page into a structured list.
    Returns [{author, title, type, estimated_minutes, locator, book_title, url}]
    or [] on failure.
    type: article | blog | chapter | accessible_chapter | tutorial | documentation | book
    locator: chapter/page info as written on the page (e.g. "Ch. 3, pp. 45-67"),
    or "" if the page doesn't specify one — needed in FlowSavvy's task notes so
    the reading is actually findable, since the title alone is truncated/short.
    book_title: the containing book's title when `title` is just a chapter/
    excerpt name, or "" when the reading itself IS the whole book/article (so
    canvas_engine.reading_task's citation doesn't lose which book a chapter's
    actually from).
    url: the reading's direct link (JHU library permalink or open-source
    copy), or "" if none — `page_text` carries it as a trailing "[URL]" after
    each linked citation (see canvas.strip_html, which preserves <a href> for
    exactly this).
    """
    prompt = (
        f"Module {module_num} Readings & Resources page:\n\n{page_text[:4000]}\n\n"
        "List every individual reading/resource as a JSON array. Each element:\n"
        '{"author":"Last, F. (or org name)","title":"Short title","type":"article|blog|chapter|'
        'accessible_chapter|tutorial|documentation|book","estimated_minutes":30,'
        '"locator":"chapter/page range as stated, e.g. \'Ch. 3, pp. 45-67\' or \'pp. 12-20\', '
        'empty string if not specified","book_title":"the containing book\'s title, ONLY when '
        '\'title\' is a chapter/excerpt name rather than the book itself — empty string otherwise",'
        '"url":"the reading\'s own direct link, copied EXACTLY from its trailing \'[URL]\' marker '
        'in the text above — empty string if it has no such marker. Never invent or guess a URL."}\n'
        "Duration guidelines — article/blog: 20-30, tutorial-with-code: 40-60, "
        "documentation: 45-60, academic chapter: 40-50, accessible chapter: 25-35, "
        "full short book: 240. Return ONLY the JSON array."
    )
    try:
        msg = _c().messages.create(
            model=config.JUDGE_MODEL, max_tokens=1000,
            messages=[{"role": "user", "content": prompt}],
        )
        _log_usage("extract_readings", config.JUDGE_MODEL, msg)
        txt = msg.content[0].text.strip()
        txt = txt[txt.find("["): txt.rfind("]") + 1]
        return json.loads(txt)
    except Exception:
        return []

def shorten_assignment_name(name, max_chars=35):
    """Shorten a long Canvas assignment name to a short, still-recognizable
    task-list label — e.g. "Predictive Policing Case Study/Evaluation Paper"
    -> "Policing Paper" — instead of a naive character slice, which would cut
    mid-word/mid-phrase and often lose exactly the words that make the title
    recognizable. Returns None on any failure; callers fall back to the
    original name (see runner._display_name, canvas_engine.split_assignment's
    `display_name`)."""
    prompt = (
        f"Shorten this assignment name to at most {max_chars} characters for a task-list "
        "title. Keep the most identifying words — the core topic and the deliverable type "
        "(e.g. \"Paper\"/\"Analysis\"/\"Prospectus\") — and drop filler words and genre "
        "qualifiers. Use standard abbreviations for well-known terms where it saves space "
        "(e.g. \"Machine Learning\" -> \"ML\", \"Artificial Intelligence\" -> \"AI\"), but "
        "otherwise do not add any word that isn't already in the original. Reply with ONLY "
        f"the shortened text, no quotes or extra punctuation.\n\nAssignment name: {name!r}"
    )
    try:
        msg = _c().messages.create(
            model=config.JUDGE_MODEL, max_tokens=30,
            messages=[{"role": "user", "content": prompt}],
        )
        _log_usage("shorten_assignment_name", config.JUDGE_MODEL, msg)
        short = msg.content[0].text.strip().strip('"').strip("'")
        return short if short and len(short) <= max_chars * 1.3 else None
    except Exception:
        return None


def propose_assignment_phases(name, description_text, atype, phase_count):
    """Propose `phase_count` content-aware phases for one Canvas assignment
    -- name, a real per-phase minutes estimate, AND exactly which numbered
    questions/sections it covers -- read from its actual instructions,
    instead of the generic per-atype template in
    canvas_tasks._DEFAULT_PHASE_NAMES with its fixed generic durations and no
    indication of scope at all (e.g. "Calculate Descriptive Statistics",
    ~45min, covering "Questions 1.1-1.5" instead of the same 80/105/75
    "Analysis" bucket for every assignment of this type). The `covers` field
    is what makes a phase actually actionable without re-reading the whole
    assignment to figure out where one phase ends and the next begins --
    e.g. "do 1.1 through 1.5, then 1.6 onwards next session" instead of two
    vague, boundary-less "Analysis" phases.
    Returns a list of `phase_count` {"name": str, "minutes": int, "covers": str}
    dicts in chronological/dependency order, or None on any failure or
    malformed output -- callers (canvas_tasks.split_assignment via its
    `phase_labels` param) fall back to the generic names AND generic fixed
    durations whenever this returns anything else."""
    if phase_count <= 1 or not description_text:
        return None
    prompt = (
        f"An assignment named {name!r} (Canvas type: {atype}) is being broken into "
        f"{phase_count} sequential work sessions on a task list, each its own calendar task. "
        "Based on its ACTUAL instructions below, propose each phase's name, a realistic time "
        "estimate in minutes, AND exactly which part of the assignment it covers, in "
        "chronological order.\n\n"
        "For the name: short (2-5 words), specific to the SUBSTANTIVE academic work this "
        "particular assignment requires — not generic labels like \"Setup\"/\"Analysis\"/"
        "\"Write-Up\" unless the instructions genuinely don't support anything more specific. "
        "Ignore generic environment/tooling setup (installing software, reading a tool's "
        "general getting-started guide, formatting/submission mechanics) when proposing "
        "phases — that's boilerplate common to every assignment in the course, not this "
        "assignment's actual work, and doesn't deserve its own phase or time budget. If the "
        "instructions reference a linked file (a problem set, dataset, or notebook) whose own "
        "content is included below, base the phases and estimates on THAT content, not the "
        "surrounding submission instructions. If, after excluding boilerplate, there genuinely "
        "isn't enough assignment-specific content to name every phase distinctly, it's fine "
        "for the later phases to be more generic (e.g. \"Complete Remaining Questions\") "
        "rather than inventing false specifics.\n\n"
        "For the coverage (`covers`): this is what makes the phase actually usable without "
        "re-reading the whole assignment to figure out where it starts and stops. If the "
        "source material has numbered questions/exercises/sections, reference their ACTUAL "
        "numbering exactly as written (e.g. \"Exercise 1, questions 1.1-1.5\", \"Questions "
        "1.6-1.7 and Exercise 2\", \"Exercise 2, all parts\") so the split lands on real "
        "question boundaries — never split a single numbered question across two phases. If "
        "the assignment has no such numbering (an essay, a discussion post), describe the "
        "scope in a short phrase instead (e.g. \"Draft the introduction and first two body "
        "paragraphs\").\n\n"
        "For the minutes estimate: look at how many actual questions/sub-parts fall in each "
        "phase, their point values, and their apparent complexity (e.g. \"compute a mean\" vs "
        "\"fit and diagnose a regression model, then write up confounders\") — don't just "
        "guess a round number. Rough per-question reference points for this kind of academic "
        "work: ~5min for a one-line calculation, ~15min for a plot plus written interpretation, "
        "~30min+ for fitting/diagnosing a model or writing a substantive multi-paragraph "
        "response. Keep each estimate between 20 and 180 minutes.\n\n"
        f"Instructions:\n{description_text[:8000]}\n\n"
        f'Reply with ONLY a JSON array of exactly {phase_count} objects, each shaped '
        '{"name": "...", "minutes": <integer>, "covers": "..."}, in order.'
    )
    try:
        msg = _c().messages.create(
            model=config.JUDGE_MODEL, max_tokens=500,
            messages=[{"role": "user", "content": prompt}],
        )
        _log_usage("propose_assignment_phases", config.JUDGE_MODEL, msg)
        txt = msg.content[0].text.strip()
        txt = txt[txt.find("["): txt.rfind("]") + 1]
        phases = json.loads(txt)
        if (isinstance(phases, list) and len(phases) == phase_count
                and all(isinstance(p, dict) and isinstance(p.get("name"), str) and p["name"].strip()
                        and isinstance(p.get("covers"), str) and p["covers"].strip()
                        and isinstance(p.get("minutes"), (int, float)) and p["minutes"] > 0
                        for p in phases)):
            return [{"name": p["name"].strip(), "minutes": int(round(p["minutes"])),
                     "covers": p["covers"].strip()} for p in phases]
        return None
    except Exception:
        return None


def weekly_digest(facts):
    """Turn the week's adherence stats into a blunt, supportive accountability
    note. This is NL synthesis — a real LLM job, not deterministic logic."""
    prompt = ("You are Brian's blunt but supportive accountability coach. From the "
              "stats, write 2-3 sentences: what he actually did this week, the ONE "
              "pattern worth fixing, and a real push for next week. Be direct and a "
              "little funny, never corny or preachy.\nStats: " + json.dumps(facts))
    msg = _c().messages.create(model=config.JUDGE_MODEL, max_tokens=220,
                               messages=[{"role": "user", "content": prompt}])
    _log_usage("weekly_digest", config.JUDGE_MODEL, msg)
    return msg.content[0].text.strip()

# NOTE: there used to be a daily_briefing() here, synthesizing the morning
# briefing text via the LLM. Retired 2026-07-15: its only remaining job was
# rephrasing attention.compute()'s already-plain-English headline in a
# slightly different voice (deadline risk and notable events had already
# been carved out to deterministic code -- see risk_tracking.py/
# notable_events.py). Not worth the cost, latency, or hallucination surface
# for a call whose real output was "restate this string, but sound more
# chief-of-staff about it." See briefing_service.build/compose_text.
