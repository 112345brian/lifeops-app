"""The `[cycle:Nd]` note tag: one module owns the format (build/parse/strip)."""
import ast, os

import pytest

from lifeops.engines import chore_engine, cycle_tag

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OWNER = "lifeops/engines/cycle_tag.py"


@pytest.mark.parametrize("days", [1, 2, 7, 21, 365])
def test_round_trip(days):
    assert cycle_tag.parse(cycle_tag.build(days)) == days
    assert cycle_tag.parse(cycle_tag.build_notes(days)) == days
    assert cycle_tag.has_tag(cycle_tag.build_notes(days))


def test_build_notes_keeps_the_page_format():
    assert cycle_tag.build_notes(7) == "<p>Recurring task.</p><p>[cycle:7d]</p>"


@pytest.mark.parametrize("notes", [
    None, "", 7, [], "no tag", "[cycle:]", "[cycle:d]", "[cycle:xd]", "[cycle:7]",
    "[cycle:-3d]", "[cycle:7days]", "[cycle: 7d]", "cycle:7d", "[Cycle:7d]", "[cycle:7d",
])
def test_malformed_or_missing_tags_do_not_parse(notes):
    assert cycle_tag.parse(notes) is None
    assert cycle_tag.has_tag(notes) is False


def test_parse_finds_tag_inside_surrounding_text_and_takes_the_first():
    assert cycle_tag.parse("<p>x</p> [cycle:14d] tail [cycle:3d]") == 14


def test_strip_removes_tag_and_empty_paragraph():
    assert cycle_tag.strip(cycle_tag.build_notes(7)) == "<p>Recurring task.</p>"
    assert cycle_tag.strip("keep [cycle:7d] me") == "keep  me"
    assert cycle_tag.strip("untouched") == "untouched"
    assert cycle_tag.strip(None) == ""
    assert cycle_tag.parse(cycle_tag.strip(cycle_tag.build_notes(7))) is None


def test_chore_engine_ignores_a_malformed_tag_but_keeps_the_batch_going():
    good = {"id": "g", "title": "Laundry", "notes": cycle_tag.build_notes(7),
            "completed_date": "2026-07-01"}
    bad = {"id": "b", "title": "Dishes", "notes": "[cycle:xd]", "completed_date": "2026-07-01"}
    out = chore_engine.plan({"completed": [bad, good]})
    assert [c["title"] for c in out["creates"]] == ["Laundry"]
    assert out["creates"][0]["dueDateTime"].startswith("2026-07-08")


def _code_strings(tree):
    """String constants that are code, not docstrings."""
    docstrings = {id(n.value) for n in ast.walk(tree)
                  if isinstance(n, ast.Expr) and isinstance(n.value, ast.Constant)}
    return [n.value for n in ast.walk(tree)
            if isinstance(n, ast.Constant) and isinstance(n.value, str)
            and id(n) not in docstrings]


def test_no_other_module_spells_the_tag_format():
    hits = []
    for top in ("lifeops", "scripts"):
        for dirpath, dirnames, filenames in os.walk(os.path.join(REPO, top)):
            dirnames[:] = [d for d in dirnames if d != "__pycache__"]
            for name in filenames:
                if not name.endswith(".py"):
                    continue
                path = os.path.join(dirpath, name)
                rel = os.path.relpath(path, REPO).replace(os.sep, "/")
                if rel == OWNER:
                    continue
                tree = ast.parse(open(path, encoding="utf-8").read())
                for s in _code_strings(tree):
                    if "cycle:" in s:
                        hits.append(f"{rel}: {s!r}")
    assert not hits, hits


def test_the_scan_sees_the_owner_spelling_the_format():
    path = os.path.join(REPO, *OWNER.split("/"))
    tree = ast.parse(open(path, encoding="utf-8").read())
    assert any("cycle:" in s for s in _code_strings(tree))


class _FakeFS:
    def __init__(self, tasks):
        self.tasks, self.created = tasks, []

    def list_items(self, **kw):
        return {"items": self.tasks}

    def create_task(self, **kw):
        self.created.append(kw)
        return {"id": "new"}


def test_recurring_page_lists_only_well_formed_cycle_tasks():
    from lifeops.panel import cycle_tasks as cycle_tasks_view
    fs = _FakeFS([
        {"id": "1", "title": "b task", "notes": cycle_tag.build_notes(7)},
        {"id": "2", "title": "A task", "notes": cycle_tag.build_notes(3), "dueDateTime": "2026-07-02T20:00:00"},
        {"id": "3", "title": "bad", "notes": "[cycle:xd]"},
        {"id": "4", "title": "none", "notes": None},
    ])
    out = cycle_tasks_view.cycle_tasks(fs)
    assert [(t["title"], t["days"]) for t in out] == [("A task", 3), ("b task", 7)]
    assert out[0]["due"] == "2026-07-02"


def test_run_chore_recreates_tagged_tasks_and_skips_malformed_tags(state):
    import datetime
    from lifeops.domains import household
    fs = _FakeFS([
        {"id": "1", "title": "Laundry", "notes": cycle_tag.build_notes(7), "lastModified": "2026-07-01T10:00:00"},
        {"id": "2", "title": "Bad", "notes": "[cycle:xd]", "lastModified": "2026-07-01T10:00:00"},
        {"id": "3", "title": "Plain", "notes": "just a note", "lastModified": "2026-07-01T10:00:00"},
    ])
    household.run_chore(fs, None, datetime.datetime(2026, 7, 2, 9, 0), state=state, touch=lambda: None)
    assert [c["title"] for c in fs.created] == ["Laundry"]
    assert cycle_tag.parse(fs.created[0]["notes"]) == 7
