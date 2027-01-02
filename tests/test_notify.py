import pytest

from lifeops.notify import Notifier
from tests.fakes import FakeFcm, FakeNtfy


def _notifier(kv, *, ntfy=None, fcm=None):
    return Notifier(ntfy=ntfy or FakeNtfy(), fcm=fcm or FakeFcm(), kv=kv)


def test_alert_routes_through_ntfy_with_panel_click(kv):
    ntfy = FakeNtfy()

    _notifier(kv, ntfy=ntfy).alert("hello", priority="high", tags=["warning"], actions=[("Open", "body")],
                                   click_anchor="settings#health")

    assert ntfy.alerts == [(("hello",), {
        "priority": "high",
        "tags": ["warning"],
        "actions": [("Open", "body")],
        "click": "https://panel/settings#health",
    })]


def test_push_briefing_routes_to_fcm(kv):
    fcm = FakeFcm(sent=True)

    result = _notifier(kv, fcm=fcm).push_briefing("2026-07-12", "text", {"gym": 2}, "abc123")

    assert fcm.briefings == [("2026-07-12", "text", {"gym": 2}, "abc123")]
    assert result is True


def test_push_next_tasks_routes_to_fcm(kv):
    fcm = FakeFcm(sent=True)

    result = _notifier(kv, fcm=fcm).push_next_tasks([{"id": "1"}], [{"title": "BBQ"}], {"fill": 0.5, "color": "yellow"}, "abc123")

    assert fcm.next_tasks == [([{"id": "1"}], [{"title": "BBQ"}], {"fill": 0.5, "color": "yellow"}, "abc123")]
    assert result is True


def test_alert_tags_msg_type(kv):
    ntfy = FakeNtfy()

    _notifier(kv, ntfy=ntfy).alert("system is down", tags=["warning"], msg_type="system_health")

    assert ntfy.alerts[0][1]["tags"] == ["warning", "system_health"]


def test_alert_default_msg_type_adds_no_tag(kv):
    ntfy = FakeNtfy()

    _notifier(kv, ntfy=ntfy).alert("plain alert")

    assert ntfy.alerts[0][1]["tags"] is None


def test_push_briefing_never_falls_back_to_ntfy(kv):
    """Unlike push_next_tasks, push_briefing has no ntfy fallback --
    runner.py's run_briefing already sends the full briefing text over ntfy
    unconditionally before this runs, so a second "FCM unavailable" alert
    on top would just be redundant noise, not a genuine fallback."""
    ntfy = FakeNtfy()

    result = _notifier(kv, ntfy=ntfy, fcm=FakeFcm(sent=False)).push_briefing("2026-07-12", "text", {"gym": 2}, "abc123")

    assert result is False
    assert ntfy.alerts == []


def test_push_next_tasks_falls_back_to_ntfy_when_fcm_noops(kv):
    ntfy = FakeNtfy()

    result = _notifier(kv, ntfy=ntfy, fcm=FakeFcm(sent=False)).push_next_tasks(
        [{"id": "1"}], [], {"fill": 0.5, "color": "yellow"}, "abc123")

    assert result is False
    assert len(ntfy.alerts) == 1
    assert "system_health" in ntfy.alerts[0][1]["tags"]


def test_push_next_tasks_no_fallback_when_fcm_sends(kv):
    ntfy = FakeNtfy()

    result = _notifier(kv, ntfy=ntfy, fcm=FakeFcm(sent=True)).push_next_tasks(
        [{"id": "1"}], [], {"fill": 0.5, "color": "yellow"}, "abc123")

    assert result is True
    assert ntfy.alerts == []


def test_push_next_tasks_fallback_dedups_within_the_same_day(kv):
    """push_next_tasks runs on the ~10-min tick cadence (runner.py) -- a
    persistently no-oping FCM must not spam an ntfy alert every tick. This
    exercises the real dedup path (alert's dedup_key) over a fake transport."""
    ntfy = FakeNtfy()
    notifier = _notifier(kv, ntfy=ntfy, fcm=FakeFcm(sent=False))

    notifier.push_next_tasks([{"id": "1"}], [], {"fill": 0.5, "color": "yellow"}, "v1")
    notifier.push_next_tasks([{"id": "1"}], [], {"fill": 0.5, "color": "yellow"}, "v2")
    notifier.push_next_tasks([{"id": "1"}], [], {"fill": 0.5, "color": "yellow"}, "v3")

    assert len(ntfy.alerts) == 1


def test_push_next_tasks_fallback_swallows_alert_failure(kv):
    """A failure sending the fallback itself (e.g. ntfy.sh briefly down)
    must not raise out of push_next_tasks -- side-channel only, its return
    value contract is untouched. (alert's own dedup_key logic separately
    guarantees it isn't marked sent on a failed send -- see
    test_alert_dedup_key_only_marks_sent_after_a_successful_send -- this
    test is specifically about push_next_tasks's own try/except.)"""
    ntfy = FakeNtfy(alert_error=RuntimeError("ntfy.sh unreachable"))

    result = _notifier(kv, ntfy=ntfy, fcm=FakeFcm(sent=False)).push_next_tasks(
        [{"id": "1"}], [], {"fill": 0.5, "color": "yellow"}, "v1")

    assert result is False


def test_alert_dedup_key_suppresses_repeat_calls_same_day(kv):
    ntfy = FakeNtfy()
    notifier = _notifier(kv, ntfy=ntfy)

    notifier.alert("gym behind", dedup_key="gym:normal")
    notifier.alert("gym behind", dedup_key="gym:normal")
    notifier.alert("gym behind", dedup_key="gym:normal")

    assert len(ntfy.alerts) == 1


def test_alert_once_is_alert_with_the_key_as_its_dedup_key(kv):
    ntfy = FakeNtfy()
    notifier = _notifier(kv, ntfy=ntfy)

    notifier.alert_once("gym:normal", "gym behind", "high", click_anchor="gym")
    notifier.alert_once("gym:normal", "gym behind", "high", click_anchor="gym")
    notifier.alert("gym behind", dedup_key="gym:normal")

    assert ntfy.alerts == [(("gym behind",), {"priority": "high", "tags": None, "actions": None,
                                                "click": "https://panel/gym"})]


def test_alert_dedup_key_does_not_cross_suppress_different_keys(kv):
    """gym/homework/social/etc. each dedup on their own key -- a homework
    alert firing today must not suppress a same-day gym alert."""
    ntfy = FakeNtfy()
    notifier = _notifier(kv, ntfy=ntfy)

    notifier.alert("gym behind", dedup_key="gym:normal")
    notifier.alert("hw due", dedup_key="hw:some-task")

    assert len(ntfy.alerts) == 2


def test_alert_without_dedup_key_always_sends(kv):
    ntfy = FakeNtfy()
    notifier = _notifier(kv, ntfy=ntfy)

    notifier.alert("one-off")
    notifier.alert("one-off")

    assert len(ntfy.alerts) == 2


def test_alert_dedup_key_only_marks_sent_after_a_successful_send(kv):
    """A failed send (ntfy.alert raising) must not mark the dedup key --
    otherwise a transient ntfy outage would silently suppress the alert for
    the rest of the day even though it never actually landed."""
    ntfy = FakeNtfy(alert_error=RuntimeError("ntfy.sh unreachable"))
    notifier = _notifier(kv, ntfy=ntfy)

    with pytest.raises(RuntimeError):
        notifier.alert("gym behind", dedup_key="gym:normal")

    ntfy.alert_error = None
    notifier.alert("gym behind", dedup_key="gym:normal")

    assert len(ntfy.alerts) == 1
