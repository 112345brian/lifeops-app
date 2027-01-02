"""Single global run-lock so only ONE runner mutates FlowSavvy at a time.

Covers the cross-task race (tick vs daily overlapping) that MultipleInstances
can't, since those are separate scheduled tasks. Stale locks (from a crashed
run) are broken after STALE seconds.
"""
import os, time, atexit, secrets
# Was 900s (15 min). If web.py's panel process gets killed externally while
# mid-request inside _exclusive() (the exact failure mode diagnosed
# 2026-07-12), this lock is orphaned and every runner.py invocation --
# signal, tick, AND daily -- gets Locked and skips its ENTIRE cycle until
# this breaks, not just one operation. LifeOps-signal exists specifically
# for ~2-min responsiveness; a 15-min stale window meant exactly the outage
# that matters most (panel already dead) also silently stalled the fast
# catch-up path 7.5x past its own design target. 300s still leaves a wide
# (5-10x) margin over any realistic single web.py request duration or
# runner tier's worst case, while cutting the blocking window 3x.
STALE = 300  # 5 min — still generous, no longer ~7x the signal loop's own cadence

class Locked(Exception):
    pass


class RunLock:
    """The lock file at ``path`` (see ``Workspace.lock_path``). One instance per
    process; ``acquire``/``release`` track the owner token it wrote."""

    def __init__(self, path):
        self.path = path
        self._owner = None

    def acquire(self):
        os.makedirs(os.path.dirname(self.path), exist_ok=True)
        # break a stale lock left by a crashed run
        try:
            if time.time() - os.path.getmtime(self.path) > STALE:
                os.remove(self.path)
        except FileNotFoundError:
            pass
        owner = f"{os.getpid()}:{secrets.token_hex(16)}"
        try:
            fd = os.open(self.path, os.O_CREAT | os.O_EXCL | os.O_WRONLY)  # atomic create
        except FileExistsError:
            raise Locked("another LifeOps run is active")
        os.write(fd, owner.encode()); os.close(fd)
        self._owner = owner
        atexit.register(self.release)

    def release(self):
        owner = self._owner
        if not owner:
            return
        try:
            with open(self.path, encoding="utf-8") as f:
                current = f.read()
            if current == owner:
                os.remove(self.path)
        except (FileNotFoundError, OSError):
            pass
        finally:
            self._owner = None
