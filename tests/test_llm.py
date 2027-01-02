"""lifeops/llm.py -- the only place the LLM is used. Previously had zero
direct test coverage (callers' tests all mock llm.* out entirely); these
exercise the JSON-boundary parsing, error handling, and usage logging
against a fake Anthropic client."""
import json

import pytest

from lifeops.llm import Llm

MODEL = "test-model"


class _FakeMessage:
    def __init__(self, text, input_tokens=10, output_tokens=20, stop_reason="end_turn"):
        self.content = [_FakeContent(text)]
        self.usage = _FakeUsage(input_tokens, output_tokens)
        self.stop_reason = stop_reason


class _FakeContent:
    def __init__(self, text):
        self.text = text


class _FakeUsage:
    def __init__(self, input_tokens, output_tokens):
        self.input_tokens = input_tokens
        self.output_tokens = output_tokens


class _FakeMessages:
    def __init__(self, responses):
        self._responses = list(responses)
        self.calls = []

    def create(self, **kwargs):
        self.calls.append(kwargs)
        return self._responses.pop(0) if len(self._responses) > 1 else self._responses[-1]


class _FakeClient:
    def __init__(self, responses):
        self.messages = _FakeMessages(responses)


class _ClientSlot:
    """Whatever client the test installs is what `Llm` gets from its `new_client`."""
    client = None


def _install_fake_client(slot, *texts, stop_reasons=None):
    stop_reasons = stop_reasons or ["end_turn"] * len(texts)
    responses = [_FakeMessage(t, stop_reason=sr) for t, sr in zip(texts, stop_reasons)]
    fake = _FakeClient(responses)
    slot.client = fake
    return fake


@pytest.fixture
def slot():
    return _ClientSlot()


@pytest.fixture
def llm(state, slot):
    return Llm(state, new_client=lambda: slot.client, model=MODEL)


# ---- categorize_unknown ----

def test_categorize_unknown_returns_valid_category(llm, slot):
    _install_fake_client(slot, '{"category": "Groceries"}')

    assert llm.categorize_unknown("Trader Joe's", 42.10, ["Groceries", "Dining"]) == "Groceries"


def test_categorize_unknown_rejects_category_not_in_allowed_list(llm, slot):
    """The model inventing a category outside the allowed list must not
    leak through -- category_names is the actual budget's category set."""
    _install_fake_client(slot, '{"category": "Made Up Category"}')

    assert llm.categorize_unknown("Weird Payee", 5.0, ["Groceries", "Dining"]) is None


def test_categorize_unknown_returns_none_for_null_category(llm, slot):
    _install_fake_client(slot, '{"category": null}')

    assert llm.categorize_unknown("???", 1.0, ["Groceries"]) is None


def test_categorize_unknown_returns_none_on_malformed_json(llm, slot):
    _install_fake_client(slot, "not json at all")

    assert llm.categorize_unknown("Payee", 1.0, ["Groceries"]) is None


def test_categorize_unknown_tolerates_prose_around_the_json(llm, slot):
    """Finds the {...} span even if the model wraps it in commentary."""
    _install_fake_client(slot, 'Sure, here you go: {"category": "Dining"} hope that helps!')

    assert llm.categorize_unknown("Cafe", 12.0, ["Groceries", "Dining"]) == "Dining"


# ---- usage logging ----
# daily_briefing (the original driver for this logging) was retired
# 2026-07-15 -- categorize_unknown exercises the same _log_usage path.

def test_usage_is_logged_per_call(state, llm, slot):
    _install_fake_client(slot, '{"category": "Groceries"}')

    llm.categorize_unknown("Trader Joe's", 42.10, ["Groceries"])

    lines = state.recent_lines(state.logs_path("llm_usage.jsonl"), 10)
    assert len(lines) == 1
    rec = json.loads(lines[0])
    assert rec["fn"] == "categorize_unknown"
    assert rec["input_tokens"] == 10
    assert rec["output_tokens"] == 20


class _DiskFullState:
    """The real state, except that appending a line fails."""
    def __init__(self, state):
        self._state = state

    def append_line(self, *a, **k):
        raise OSError("disk full")

    def __getattr__(self, name):
        return getattr(self._state, name)


def test_usage_logging_failure_never_breaks_the_actual_call(state, llm, slot):
    """_log_usage is explicitly best-effort -- a broken usage log must not
    take down the feature it's just observing."""
    _install_fake_client(slot, '{"category": "Groceries"}')
    llm = Llm(_DiskFullState(state), new_client=lambda: slot.client, model=MODEL)

    assert llm.categorize_unknown("Trader Joe's", 42.10, ["Groceries"]) == "Groceries"
