import pytest
import requests

from lifeops import ntfy
from lifeops.settings import NtfySettings


class _Http:
    """Records every POST; `response` is what each returns."""
    def __init__(self, response=None):
        self.posts = []
        self.response = response or _Response()

    def post(self, url, **kwargs):
        self.posts.append((url, kwargs))
        return self.response


class _Response:
    def __init__(self, error=None):
        self._error = error

    def raise_for_status(self):
        if self._error is not None:
            raise self._error


def test_alert_raises_when_ntfy_rejects_message():
    http = _Http(_Response(error=requests.HTTPError("503")))

    with pytest.raises(requests.HTTPError):
        ntfy.Ntfy(http, NtfySettings(signal_topic="", alerts_topic="alerts", panel_url="")).alert("hello")


def test_alert_is_noop_without_topic():
    http = _Http()

    ntfy.Ntfy(http, NtfySettings(signal_topic="", alerts_topic="", panel_url="")).alert("hello")

    assert http.posts == []


def test_poll_is_empty_without_a_signal_topic():
    class _NoGet:
        def get(self, *a, **k):
            raise AssertionError("must not call out without a topic")
    assert ntfy.Ntfy(_NoGet(), NtfySettings(signal_topic="", alerts_topic="a", panel_url="")).poll() == []


def test_alert_actions_post_back_to_the_signal_topic_and_click_goes_through():
    http = _Http()
    ntfy.Ntfy(http, NtfySettings(signal_topic="sig", alerts_topic="alerts", panel_url="")).alert(
        "hello", actions=[("Skip", "meal-skip")], click="https://x/y")
    url, kwargs = http.posts[0]
    assert url == "https://ntfy.sh/alerts"
    assert "https://ntfy.sh/sig, method=POST, body=meal-skip" in kwargs["headers"]["Actions"]
    assert kwargs["headers"]["Click"] == "https://x/y"


def test_alert_has_no_action_buttons_without_a_signal_topic():
    http = _Http()
    ntfy.Ntfy(http, NtfySettings(signal_topic="", alerts_topic="alerts", panel_url="")).alert(
        "hello", actions=[("Skip", "meal-skip")])
    assert "Actions" not in http.posts[0][1]["headers"]


def test_panel_url_joins_page_and_anchor_onto_the_configured_base_and_is_none_when_blank():
    on = ntfy.Ntfy(_Http(), NtfySettings(signal_topic="", alerts_topic="", panel_url="https://pc.ts.net/"))
    assert on.panel_url("settings#accounts") == "https://pc.ts.net/settings#accounts"
    assert on.panel_url() == "https://pc.ts.net"
    off = ntfy.Ntfy(_Http(), NtfySettings(signal_topic="", alerts_topic="", panel_url=""))
    assert off.panel_url("gym") is None
