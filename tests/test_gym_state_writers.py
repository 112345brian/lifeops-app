"""gym state is split into one key per concern so no writer can replace
another's field (the backfill used to load the whole gym_state document, make
FlowSavvy calls, then save it whole, losing a sick-until set meanwhile)."""
import datetime

from lifeops import gym_state
from lifeops.domains import gym_panel, household

NOW = datetime.datetime(2026, 7, 8, 12, 0, 0)
LEGACY = "gym_state.json"


class _FS:
    """list_items hook runs while the backfill is 'in flight'."""
    def __init__(self, during_calls=None):
        self.during_calls = during_calls
        self.deleted = []
        self.updated = []

    def list_items(self, **kw):
        if self.during_calls:
            self.during_calls()
        return {"items": []}

    def delete_item(self, iid):
        self.deleted.append(iid)

    def update_task(self, iid, **kw):
        self.updated.append(iid)


def _manual_task():
    return {"id": "g1", "itemType": "task", "title": "Gym", "notes": "",
            "startDateTime": "2026-07-05T10:00:00", "endDateTime": "2026-07-05T11:00:00"}


def test_sick_until_set_during_a_backfill_survives_it(history, state):
    fs = _FS(during_calls=lambda: gym_panel.set_sick_until("2026-07-12", state=state))

    handled = household._gym_backfill(fs, NOW, [_manual_task()], history=history, state=state, touch=lambda: None)

    assert handled == {"g1"}
    assert gym_state.sick_until(state) == "2026-07-12"
    assert gym_state.backfills(state) == {"g1": "2026-07-08"}


def test_both_writers_interleaved_in_either_order_both_survive(state):
    # writer A loads, writer B saves its field, writer A saves its field
    mine = gym_state.backfills(state)
    gym_state.save_sick_until(state, "2026-07-12")
    mine["x"] = "2026-07-08"
    gym_state.save_backfills(state, mine)
    assert (gym_state.sick_until(state), gym_state.backfills(state)) == ("2026-07-12", {"x": "2026-07-08"})

    # and the other way round
    sick = gym_state.sick_until(state)
    gym_state.save_backfills(state, {"y": "2026-07-09"})
    gym_state.save_sick_until(state, "")
    assert sick == "2026-07-12"
    assert (gym_state.sick_until(state), gym_state.backfills(state)) == ("", {"y": "2026-07-09"})


def test_each_writer_touches_only_its_own_key(state):
    gym_state.save_sick_until(state, "2026-07-12")
    gym_state.save_backfills(state, {"a": "2026-07-01"})
    gym_state.save_blocks(state, ["2026-07-20"], datetime.date(2026, 7, 8))
    assert state.load_json(state.logs_path(gym_state.SICK_UNTIL_KEY)) == "2026-07-12"
    assert state.load_json(state.logs_path(gym_state.BACKFILLS_KEY)) == {"a": "2026-07-01"}
    assert state.load_json(state.logs_path(LEGACY), default=None) is None      # never written


def test_existing_gym_state_document_is_still_honored(state):
    state.save_json_atomic(state.logs_path(LEGACY), {
        "sick_until": "2026-07-14", "logged_backfills": {"old": "2026-07-01"}, "other": 1})
    assert gym_state.sick_until(state) == "2026-07-14"
    assert gym_state.backfills(state) == {"old": "2026-07-01"}


def test_new_key_wins_over_legacy_and_clearing_is_not_undone_by_it(state):
    state.save_json_atomic(state.logs_path(LEGACY), {"sick_until": "2026-07-14"})
    gym_panel.set_sick_until("", state=state)                   # user clears it
    assert gym_state.sick_until(state) == ""                    # stale legacy value must not return
    gym_panel.set_sick_until("2026-07-20", state=state)
    assert gym_state.sick_until(state) == "2026-07-20"


def test_backfill_migrates_legacy_receipts_without_losing_them(history, state):
    state.save_json_atomic(state.logs_path(LEGACY), {"logged_backfills": {"old": "2026-07-05"},
                                                      "sick_until": "2026-07-14"})
    household._gym_backfill(_FS(), NOW, [_manual_task()], history=history, state=state, touch=lambda: None)
    assert gym_state.backfills(state) == {"old": "2026-07-05", "g1": "2026-07-08"}
    assert gym_state.sick_until(state) == "2026-07-14"          # legacy value still read


def test_corrupt_or_wrong_typed_documents_degrade_to_empty(state):
    state.save_json_atomic(state.logs_path(LEGACY), ["not", "a", "dict"])
    state.save_json_atomic(state.logs_path(gym_state.BACKFILLS_KEY), "nope")
    assert gym_state.sick_until(state) == ""
    assert gym_state.backfills(state) == {}
