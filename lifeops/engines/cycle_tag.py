"""The one place the ``[cycle:Nd]`` note tag's format is written down.

A FlowSavvy task whose notes carry ``[cycle:7d]`` is a managed recurring chore:
when it is completed the chore engine recreates it N days later. The tag is
built here (by the Recurring page), parsed here (by the chore engine, the
Recurring page listing, and the runner's completed-task prefilter) and stripped
here. No other module may spell the regex or the ``[cycle:`` literal (see
tests/test_cycle_tag.py).

Pure: stdlib only, so the engines may import it.
"""
import re

_TAG = re.compile(r"\[cycle:(\d+)d\]")
_EMPTY_PARAGRAPH = re.compile(r"<p>\s*</p>")


def build(days):
    """The tag text for a cycle of `days` days."""
    return f"[cycle:{int(days)}d]"


def build_notes(days):
    """The notes body the Recurring page writes for a new cycle task."""
    return f"<p>Recurring task.</p><p>{build(days)}</p>"


def parse(notes):
    """Cycle length in days from the first well-formed tag in `notes`, or None
    when there is no tag, the tag is malformed (``[cycle:xd]``, ``[cycle:7]``,
    ``[cycle:-3d]``), or `notes` is not a string."""
    if not isinstance(notes, str):
        return None
    m = _TAG.search(notes)
    return int(m.group(1)) if m else None


def has_tag(notes):
    """True when `notes` carries a well-formed tag (a managed chore)."""
    return parse(notes) is not None


def strip(notes):
    """`notes` without any cycle tag (and without the paragraph left empty by
    removing it). Non-strings and untagged notes come back unchanged / as ''."""
    if not isinstance(notes, str):
        return ""
    return _EMPTY_PARAGRAPH.sub("", _TAG.sub("", notes)).strip()
