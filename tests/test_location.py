import time

from lifeops import location


def test_set_location_rejects_malformed_input(tmp_path, state):

    assert location.set_location(None, -76.61, state=state) is False
    assert location.set_location("not-a-number", -76.61, state=state) is False
    assert location.set_location(39.29, 200, state=state) is False  # lon out of range
    assert location.set_location(91, -76.61, state=state) is False  # lat out of range
    assert state.load_json(state.logs_path("phone_location.json")) is None


def test_set_location_persists_and_round_trips(tmp_path, state):

    assert location.set_location(39.29, -76.61, state=state) is True
    assert location.get_location(state=state) == ("39.29", "-76.61")

    saved = state.load_json(state.logs_path("phone_location.json"))
    assert saved["lat"] == 39.29
    assert saved["lon"] == -76.61


def test_set_location_last_write_wins(tmp_path, state):

    location.set_location(39.29, -76.61, state=state)
    location.set_location(40.71, -74.01, state=state)

    assert location.get_location(state=state) == ("40.71", "-74.01")


def test_get_location_returns_none_when_never_reported(tmp_path, state):

    assert location.get_location(state=state) is None


def test_get_location_returns_none_when_stale(tmp_path, state):
    location.set_location(39.29, -76.61, state=state)
    path = state.logs_path("phone_location.json")
    data = state.load_json(path)
    data["reported_at"] = time.time() - location._MAX_AGE_SECONDS - 1
    state.save_json_atomic(path, data)

    assert location.get_location(state=state) is None
