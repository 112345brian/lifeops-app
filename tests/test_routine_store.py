import pytest

from lifeops import routine_store


def test_load_routine_defaults_when_nothing_persisted(tmp_path, state):

    routine, extra = routine_store.load_routine("gym", state=state)

    assert routine.times == 4
    assert routine.per_days == 7
    assert routine.anchor == "window"
    assert extra == {"floor": 3, "max_consecutive": 2}


def test_load_routine_defaults_for_partner_and_friends(tmp_path, state):

    partner, partner_extra = routine_store.load_routine("partner", state=state)
    friends, friends_extra = routine_store.load_routine("friends", state=state)

    assert (partner.times, partner.per_days, partner.anchor) == (1, 7, "since_last")
    assert (friends.times, friends.per_days, friends.anchor) == (1, 7, "since_last")
    assert partner_extra == {}
    assert friends_extra == {}


def test_load_routine_defaults_for_meal(tmp_path, state):

    meal, extra = routine_store.load_routine("meal", state=state)

    assert (meal.times, meal.per_days, meal.anchor) == (1, 6, "since_last")
    assert extra == {}


def test_save_routine_overrides_a_single_field_without_resetting_others(tmp_path, state):

    routine_store.save_routine("gym", times=5, state=state)
    routine, extra = routine_store.load_routine("gym", state=state)

    assert routine.times == 5
    assert routine.per_days == 7          # untouched default preserved
    assert extra == {"floor": 3, "max_consecutive": 2}


def test_save_routine_twice_merges_rather_than_replaces(tmp_path, state):

    routine_store.save_routine("partner", per_days=3, state=state)
    routine_store.save_routine("partner", times=2, state=state)
    routine, _ = routine_store.load_routine("partner", state=state)

    assert routine.times == 2
    assert routine.per_days == 3


def test_save_routine_does_not_affect_other_routines(tmp_path, state):

    routine_store.save_routine("partner", per_days=3, state=state)
    friends, _ = routine_store.load_routine("friends", state=state)

    assert friends.per_days == 7


def test_load_routine_rejects_unknown_id(tmp_path, state):

    with pytest.raises(ValueError, match="unknown routine id"):
        routine_store.load_routine("gymm", state=state)


def test_save_routine_rejects_unknown_id_instead_of_silently_writing_it(tmp_path, state):
    """A typo'd routine id must fail loudly, not silently create an
    override nothing will ever read -- that would look like it worked."""

    with pytest.raises(ValueError, match="unknown routine id"):
        routine_store.save_routine("gymm", times=5, state=state)

    overrides = state.load_json(
        state.logs_path("routines.json"), default={})
    assert overrides == {}


@pytest.mark.parametrize("bad_value", [0, -1, "4", 4.0, True])
def test_save_routine_rejects_invalid_times(tmp_path, bad_value, state):

    with pytest.raises(ValueError, match="times must be a positive int"):
        routine_store.save_routine("gym", times=bad_value, state=state)


def test_save_routine_rejects_invalid_anchor(tmp_path, state):

    with pytest.raises(ValueError, match="anchor must be one of"):
        routine_store.save_routine("gym", anchor="bogus", state=state)


def test_save_routine_validates_against_merged_config_not_just_the_partial_update(tmp_path, state):
    """A partial save_routine(times=5) call has no `anchor` of its own --
    validation must check it against the EXISTING persisted/default value,
    not reject a perfectly valid partial update for "missing" fields it
    never touched."""

    routine_store.save_routine("gym", times=5, state=state)   # must not raise
    routine, _ = routine_store.load_routine("gym", state=state)
    assert routine.times == 5
