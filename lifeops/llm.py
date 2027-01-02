"""The ONLY place the LLM is used: bounded judgment calls.

Each function takes structured facts and returns a structured decision — never
free-roaming. Used for the genuinely subjective slivers (e.g. categorizing a
novel payee). Everything deterministic lives in the engines, not here.
"""
import json, time
from types import SimpleNamespace
from anthropic import Anthropic
from . import claude_plan


class _PlanMessages:
    """The one part of the Anthropic client used here, answered by the plan.
    The plan sets no reply length, so max_tokens is not passed on."""

    def __init__(self, complete):
        self._complete = complete

    def create(self, model, max_tokens, messages):
        text, usage = self._complete(messages[0]["content"], model)
        return SimpleNamespace(
            content=[SimpleNamespace(text=text)],
            usage=SimpleNamespace(input_tokens=usage.get("input_tokens", 0),
                                  output_tokens=usage.get("output_tokens", 0)))


def new_anthropic_client(settings, complete=claude_plan.complete):
    """The client `settings` (LlmSettings) asks for: the real Anthropic one, or
    a stand-in answered on the Claude plan through `complete(prompt, model)`.
    The composition root binds it and hands it to `Llm` as its `new_client`."""
    if settings.backend == "plan":
        return SimpleNamespace(messages=_PlanMessages(complete))
    return Anthropic(
        api_key=settings.api_key,
        timeout=settings.timeout_seconds,
        max_retries=settings.max_retries,
    )


class Llm:
    """The LLM client plus its append-only usage log. Built over the
    collaborators it uses: a ``StateStore`` it persists usage to and
    ``new_client()``, which makes the Anthropic-style client (called lazily, on
    first use, so an install with no key never builds one). `model` is the
    model id every judgment call runs on (LlmSettings.model)."""

    def __init__(self, state, new_client, model):
        self._state = state
        self._new_client = new_client
        self._model = model
        self._client = None

    def _c(self):
        if self._client is None:
            self._client = self._new_client()
        return self._client

    def _usage_log_file(self):
        return self._state.logs_path("llm_usage.jsonl")

    def _log_usage(self, fn_name, model, msg):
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
            path = self._usage_log_file()
            line = json.dumps({
                "ts": time.time(), "fn": fn_name, "model": model,
                "input_tokens": usage.input_tokens, "output_tokens": usage.output_tokens,
            })
            self._state.append_line(path, line)
        except Exception:
            pass  # cost visibility is a nice-to-have, never worth failing the actual call over

    def categorize_unknown(self, payee, amount, category_names):
        """Pick the best category for a novel/ambiguous transaction, or None if
        even the model shouldn't guess. Returns a category name from the list or None."""
        prompt = (
            "You categorize one bank transaction for a personal budget. "
            f"Payee: {payee!r}. Amount: {amount:.2f}. "
            f"Allowed categories: {category_names}. "
            "Reply with ONLY a JSON object {\"category\": \"<one of the allowed names, "
            "or null if genuinely unclear>\"}. Do not invent categories."
        )
        msg = self._c().messages.create(
            model=self._model, max_tokens=100,
            messages=[{"role": "user", "content": prompt}],
        )
        self._log_usage("categorize_unknown", self._model, msg)
        try:
            txt = msg.content[0].text.strip()
            txt = txt[txt.find("{"): txt.rfind("}") + 1]
            cat = json.loads(txt).get("category")
            return cat if cat in category_names else None
        except Exception:
            return None

    def weekly_digest(self, facts):
        """Turn the week's adherence stats into a blunt, supportive accountability
        note. This is NL synthesis — a real LLM job, not deterministic logic."""
        prompt = ("You are the user's blunt but supportive accountability coach. From the "
                  "stats, write 2-3 sentences: what he actually did this week, the ONE "
                  "pattern worth fixing, and a real push for next week. Be direct and a "
                  "little funny, never corny or preachy.\nStats: " + json.dumps(facts))
        msg = self._c().messages.create(model=self._model, max_tokens=220,
                                   messages=[{"role": "user", "content": prompt}])
        self._log_usage("weekly_digest", self._model, msg)
        return msg.content[0].text.strip()

    # NOTE: there used to be a daily_briefing() here, synthesizing the morning
    # briefing text via the LLM. Retired 2026-07-15: its only remaining job was
    # rephrasing attention.compute()'s already-plain-English headline in a
    # slightly different voice (deadline risk and notable events had already
    # been carved out to deterministic code -- see risk_tracking.py/
    # notable_events.py). Not worth the cost, latency, or hallucination surface
    # for a call whose real output was "restate this string, but sound more
    # chief-of-staff about it." See briefing_service.build/compose_text.
