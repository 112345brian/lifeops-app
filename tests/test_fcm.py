import json

import pytest

from lifeops import fcm
from lifeops.settings import FcmSettings

NO_KEY = FcmSettings(service_account_file="")   # no key on disk: every send no-ops


class _Transport:
    """Stands in for fcm.FirebaseTransport: records every (data, token) sent, or raises."""
    def __init__(self, error=None):
        self.sent = []
        self.error = error

    def send(self, data, token):
        if self.error is not None:
            raise self.error
        self.sent.append((data, token))


def _fcm(local_kv, transport=None, settings=NO_KEY):
    return fcm.Fcm(local_kv=local_kv, transport=transport or _Transport(), settings=settings)


def _credentials(tmp_path):
    """Settings pointing at a service-account key that exists on disk."""
    fake_cred_file = tmp_path / "service-account.json"
    fake_cred_file.write_text("{}", encoding="utf-8")
    return FcmSettings(service_account_file=str(fake_cred_file))


def test_register_token_rejects_malformed_input(local_kv):

    assert fcm.register_token(None, local_kv=local_kv) is False
    assert fcm.register_token(123, local_kv=local_kv) is False
    assert fcm.register_token("too-short", local_kv=local_kv) is False
    assert fcm.register_token("x" * 4097, local_kv=local_kv) is False
    assert local_kv.get("fcm_token") is None


def test_register_token_persists_and_round_trips(local_kv):
    token = "d" * 20 + ":APA91b" + "x" * 100

    assert fcm.register_token(token, local_kv=local_kv) is True
    assert fcm._device_token(local_kv) == token

    saved = local_kv.get("fcm_token")
    assert saved["token"] == token
    # registered_at is a real, parseable ISO-8601 timestamp -- this is what
    # /api/health uses to compute token age.
    import datetime
    datetime.datetime.fromisoformat(saved["registered_at"])


def test_register_token_last_write_wins(local_kv):
    token_a = "a" * 20
    token_b = "b" * 20

    fcm.register_token(token_a, local_kv=local_kv)
    fcm.register_token(token_b, local_kv=local_kv)

    assert fcm._device_token(local_kv) == token_b


def test_send_briefing_noop_without_registered_token(local_kv):
    """No token on file -- must not even attempt to import/call
    firebase_admin, so this is safe to run without real Firebase
    credentials configured. Must return False (nothing was sent) so
    runner.py's _push_with_ack can tell "no-op" apart from "sent, awaiting
    ack" instead of marking this unacked forever."""

    assert _fcm(local_kv).send_briefing("2026-07-13", "text", {"gym": 2}, "v1") is False


def test_send_records_last_send_outcome_on_noop(local_kv):
    """Even a no-op (no token registered) should durably record the attempt
    so /api/health can surface "sends have been no-oping" instead of just
    silence."""

    _fcm(local_kv).send_briefing("2026-07-13", "text", {"gym": 2}, "v1")

    last_send = local_kv.get("fcm_last_send")
    assert last_send["type"] == "briefing"
    assert last_send["ok"] is False
    assert last_send["at"]


def test_send_records_last_send_outcome_on_success(tmp_path, local_kv):
    fcm.register_token("d" * 20, local_kv=local_kv)
    creds = _credentials(tmp_path)

    _fcm(local_kv, settings=creds).send_next_tasks([{"id": "1"}], [], {"fill": 0.0, "color": "red"}, "abc123")

    last_send = local_kv.get("fcm_last_send")
    assert last_send["type"] == "next_tasks"
    assert last_send["ok"] is True
    assert last_send["at"]


def test_send_records_ok_false_when_messaging_send_raises(tmp_path, local_kv):
    """A real send failure (e.g. the "Message is too large" case this repo
    has hit in production, or a stale/UnregisteredError token) must still
    update fcm_last_send to ok=False -- otherwise the health record keeps
    reporting the previous call's "ok": True indefinitely, exactly the
    failure mode this record exists to surface."""
    fcm.register_token("d" * 20, local_kv=local_kv)
    creds = _credentials(tmp_path)
    transport = _Transport(error=RuntimeError("simulated send failure"))

    with pytest.raises(RuntimeError):
        _fcm(local_kv, transport, creds).send_next_tasks([{"id": "1"}], [], {"fill": 0.0, "color": "red"}, "abc123")

    last_send = local_kv.get("fcm_last_send")
    assert last_send["type"] == "next_tasks"
    assert last_send["ok"] is False
    assert last_send["at"]


def test_send_next_tasks_noop_without_registered_token(local_kv):

    assert _fcm(local_kv).send_next_tasks([{"id": "1"}], [{"title": "BBQ"}], {"fill": 0.5, "color": "yellow"}, "v1") is False


def test_send_briefing_and_next_tasks_use_distinct_message_types(tmp_path, local_kv):
    """Both go through the shared _send helper, which is what the Android
    side dispatches on to pick the right persist worker -- confirms they're
    actually distinguishable, not just both saying "payload"."""
    fcm.register_token("d" * 20, local_kv=local_kv)
    creds = _credentials(tmp_path)
    transport = _Transport()
    client = _fcm(local_kv, transport, creds)

    client.send_briefing("2026-07-13", "text", {"gym": 2}, "v1")
    client.send_next_tasks([{"id": "1"}], [{"title": "BBQ"}], {"fill": 0.5, "color": "yellow"}, "v2")

    calls = [(d["type"], json.loads(d["payload"]), d["version"]) for d, _ in transport.sent]
    assert calls == [
        ("briefing", {"date": "2026-07-13", "text": "text", "facts": {"gym": 2}}, "v1"),
        ("next_tasks", {"tasks": [{"id": "1"}], "events": [{"title": "BBQ"}], "gym_ring": {"fill": 0.5, "color": "yellow"}}, "v2"),
    ]


def test_send_briefing_drops_client_unused_facts_and_trims_reasons(tmp_path, local_kv):
    """overdue/coursework_at_risk/due_today have zero readers in
    BriefingState.fromJson and attention.reasons only needs domain+severity
    client-side (see AttentionReason's docstring) -- these were pushing real
    briefings over Android's 4KB FCM data-message cap. Confirms the trim
    drops exactly those keys and reduces reasons to domain+severity, while
    leaving every other fact (including ones fromJson DOES read) untouched."""
    fcm.register_token("d" * 20, local_kv=local_kv)
    creds = _credentials(tmp_path)
    transport = _Transport()

    facts = {
        "gym_last_7d": 2,
        "overdue": [{"title": "Long overdue reading", "due_in_h": -100, "due": "2026-07-01T00:00:00"}],
        "coursework_at_risk": ["Some paper"],
        "due_today": ["Some task"],
        "attention": {
            "state": "risk", "symbol": "◆", "label": "RISK", "headline": "Do it now.",
            "reasons": [{"domain": "coursework", "severity": "risk",
                         "title": "Overdue: Long overdue reading",
                         "recommended_action": "Do it now.", "due": "2026-07-01T00:00:00"}],
        },
    }

    _fcm(local_kv, transport, creds).send_briefing("2026-07-13", "text", facts, "v1")

    calls = [(d["type"], json.loads(d["payload"]), d["version"]) for d, _ in transport.sent]
    assert calls == [("briefing", {"date": "2026-07-13", "text": "text", "facts": {
        "gym_last_7d": 2,
        "attention": {
            "state": "risk", "symbol": "◆", "label": "RISK", "headline": "Do it now.",
            "reasons": [{"domain": "coursework", "severity": "risk"}],
        },
    }}, "v1")]


def test_send_embeds_version_in_message_data_for_ack_round_trip(tmp_path, local_kv):
    """The version travels in the actual FCM message data, not just as a
    Python-side parameter -- this is what the client echoes back as
    ack:<type>:<version>, so it has to actually reach the device."""
    fcm.register_token("d" * 20, local_kv=local_kv)
    creds = _credentials(tmp_path)
    transport = _Transport()

    result = _fcm(local_kv, transport, creds).send_next_tasks([{"id": "1"}], [], {"fill": 0.0, "color": "red"}, "abc123")

    assert result is True
    assert len(transport.sent) == 1
    data, token = transport.sent[0]
    assert token == "d" * 20
    assert data["type"] == "next_tasks"
    assert data["version"] == "abc123"


def test_health_reports_token_age_and_last_send_from_the_injected_clock(local_kv):
    import datetime
    from lifeops import fcm
    local_kv.set(fcm.TOKEN_KEY, {"token": "t" * 20, "registered_at": "2026-07-13T06:00:00"})
    local_kv.set(fcm.LAST_SEND_KEY, {"type": "briefing", "ok": True, "at": "2026-07-13T07:00:00"})
    h = fcm.health(local_kv=local_kv, now=datetime.datetime(2026, 7, 13, 9, 30))
    assert h == {"fcm_token_registered": True, "fcm_token_age_hours": 3.5,
                 "fcm_last_send": {"type": "briefing", "ok": True, "at": "2026-07-13T07:00:00"}}


def test_health_with_nothing_stored_and_with_a_future_or_bad_timestamp(local_kv):
    import datetime
    from lifeops import fcm
    now = datetime.datetime(2026, 7, 13, 9, 30)
    assert fcm.health(local_kv=local_kv, now=now) == {
        "fcm_token_registered": False, "fcm_token_age_hours": None, "fcm_last_send": None}
    local_kv.set(fcm.TOKEN_KEY, {"token": "t" * 20, "registered_at": "2026-07-13T10:00:00"})
    assert fcm.health(local_kv=local_kv, now=now)["fcm_token_age_hours"] == 0.0     # DST-style negative clamps
    local_kv.set(fcm.TOKEN_KEY, {"token": "t" * 20, "registered_at": "garbage"})
    assert fcm.health(local_kv=local_kv, now=now)["fcm_token_age_hours"] is None


def test_only_the_fcm_module_touches_its_state_keys():
    import os, re
    root = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "lifeops")
    hits = []
    for dirpath, dirnames, files in os.walk(root):
        dirnames[:] = [d for d in dirnames if d != "__pycache__"]
        for f in files:
            if f.endswith(".py") and f != "fcm.py":
                if re.search(r"""kv\.(get|set)\(\s*["']fcm_""", open(os.path.join(dirpath, f), encoding="utf-8").read()):
                    hits.append(f)
    assert hits == [], hits
