import sqlite3

from lifeops.db import Database, KeyValue


class _LockedDatabase:
    """A Database whose every connection attempt hits a writer lock."""
    def conn(self):
        raise sqlite3.OperationalError("database is locked")


def test_keyvalue_get_set_round_trip(local_kv):
    local_kv.set("fcm_token", {"token": "abc123"})

    assert local_kv.get("fcm_token") == {"token": "abc123"}


def test_keyvalue_get_returns_default_when_missing(local_kv):
    assert local_kv.get("weather_grid_cache", default={}) == {}


def test_keyvalue_get_degrades_to_default_on_locked_database():
    """Mirrors StateStore.load_json's contract -- fcm._device_token and
    weather._load_grid_cache each caught their own I/O errors broadly
    before this migration, so get must keep degrading gracefully rather
    than propagating a lock/corruption error."""
    kv = KeyValue(_LockedDatabase())

    assert kv.get("fcm_token", default={"fallback": True}) == {"fallback": True}


def test_local_db_is_independent_of_state_db(local_kv, state_db):
    """logs/local.db and private/logs/state.db must be two separate files --
    local.db is never backed up (see db.py's module docstring), so a key
    written there must not be visible through the tracked state.db."""
    local_kv.set("fcm_token", {"token": "xyz"})

    conn = state_db.conn()
    try:
        row = conn.execute("SELECT value FROM kv_state WHERE key='fcm_token'").fetchone()
    finally:
        conn.close()
    assert row is None


def test_state_kv_get_set_round_trip(kv):
    kv.set("notify:alert_dedup:gym:normal", {"date": "2026-07-30"})

    assert kv.get("notify:alert_dedup:gym:normal") == {"date": "2026-07-30"}


def test_state_kv_get_returns_default_when_missing(kv):
    assert kv.get("notify:alert_dedup:nothing-here", default={}) == {}


def test_state_kv_get_degrades_to_default_on_locked_database():
    kv = KeyValue(_LockedDatabase())

    assert kv.get("notify:alert_dedup:gym:normal", default={"fallback": True}) == {"fallback": True}


def test_state_kv_write_is_visible_through_the_durable_state_db_not_local_db(kv, workspace):
    """The inverse of test_local_db_is_independent_of_state_db: a write through
    the state.db KeyValue must land in the tracked, backed-up state.db, not
    the ephemeral, never-backed-up local.db -- this is the whole point of
    notify.py's alert-dedup marks needing to survive a restore, unlike FCM
    token/weather cache, which don't."""
    kv.set("notify:alert_dedup:gym:normal", {"date": "2026-07-30"})

    conn = Database(workspace.local_db_path).conn()
    try:
        row = conn.execute(
            "SELECT value FROM kv_state WHERE key='notify:alert_dedup:gym:normal'").fetchone()
    finally:
        conn.close()
    assert row is None
