import os

from lifeops.lock import Locked, RunLock
import pytest


def test_release_only_removes_lock_owned_by_this_process(tmp_path):
    path = tmp_path / "lifeops.lock"
    path.write_text("another-owner", encoding="utf-8")
    run_lock = RunLock(str(path))
    run_lock._owner = "our-old-owner"

    run_lock.release()

    assert path.read_text(encoding="utf-8") == "another-owner"


def test_acquire_and_release_round_trip(tmp_path):
    path = tmp_path / "lifeops.lock"
    run_lock = RunLock(str(path))

    run_lock.acquire()
    owner = path.read_text(encoding="utf-8")
    assert owner.startswith(str(os.getpid()) + ":")

    run_lock.release()
    assert not path.exists()


def test_second_lock_over_the_same_path_is_refused_while_held(tmp_path):
    path = str(tmp_path / "lifeops.lock")
    first, second = RunLock(path), RunLock(path)
    first.acquire()
    try:
        with pytest.raises(Locked):
            second.acquire()
    finally:
        first.release()


def test_locks_over_different_paths_do_not_interfere(tmp_path):
    a, b = RunLock(str(tmp_path / "a.lock")), RunLock(str(tmp_path / "b.lock"))
    a.acquire(); b.acquire()
    a.release(); b.release()
