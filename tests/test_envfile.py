"""One .env parser, used by config, the settings page reader and the writer."""
import os, re

import pytest

from lifeops import envfile
from lifeops.routers import core, settings

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def test_plain_assignments_and_whitespace():
    assert envfile.parse("A=1\n  B = two words  \nC=\n") == {"A": "1", "B": "two words", "C": ""}


def test_comments_blank_lines_and_junk_are_ignored():
    text = "# comment\n\n   \n  # indented comment\nno equals here\n=novalue\nBAD KEY=1\n1BAD=1\nOK=1\n"
    assert envfile.parse(text) == {"OK": "1"}


def test_value_may_contain_equals_and_hash():
    assert envfile.parse("URL=https://h/p?a=b#frag\nT=abc # not a comment\n") == {
        "URL": "https://h/p?a=b#frag", "T": "abc # not a comment"}


def test_export_prefix():
    assert envfile.parse("export A=1\nexport   B='x'\nexportC=3\n") == {"A": "1", "B": "x", "exportC": "3"}


@pytest.mark.parametrize("raw, expected", [
    ('"quoted value"', "quoted value"),
    ("'single quoted'", "single quoted"),
    ('"  keeps  spaces  "', "  keeps  spaces  "),
    ('"say \\"hi\\""', 'say "hi"'),
    ('"back\\\\slash"', "back\\slash"),
    ('"C:\\new\\path.json"', "C:\\new\\path.json"),      # only \" and \\ are escapes
    ("'raw \\n stays'", "raw \\n stays"),
    ('"text" # trailing', "text"),
    ('""', ""),
    ("''", ""),
    ('"unterminated', '"unterminated'),
    ("it's fine", "it's fine"),
])
def test_quoting(raw, expected):
    assert envfile.parse(f"K={raw}\n")["K"] == expected


def test_bom_on_first_line():
    assert envfile.parse("\ufeffFIRST=1\nSECOND=2\n") == {"FIRST": "1", "SECOND": "2"}


def test_bom_in_a_file_on_disk(tmp_path):
    p = tmp_path / ".env"
    p.write_bytes(b"\xef\xbb\xbfFIRST=1\nSECOND=2\n")
    assert envfile.read(p) == {"FIRST": "1", "SECOND": "2"}
    assert envfile.read_value(str(p), "FIRST") == "1"


def test_crlf_line_endings(tmp_path):
    p = tmp_path / ".env"
    p.write_bytes(b"A=1\r\nB=\"two\"\r\n")
    assert envfile.read(p) == {"A": "1", "B": "two"}


def test_first_occurrence_wins():
    assert envfile.parse("A=1\nA=2\n") == {"A": "1"}


def test_missing_file_reads_as_empty(tmp_path):
    assert envfile.read(tmp_path / "nope") == {}
    assert envfile.read_value(str(tmp_path / "nope"), "A") == ""
    assert envfile.read_value(str(tmp_path / "nope"), "A", default="d") == "d"


@pytest.mark.parametrize("value", [
    "plain", "", "with = equals", "has # hash", "  padded  ", '"starts with quote', "ends with quote'",
    "'single'", 'say "hi"', "back\\slash", "C:\\new\\path", "ünïcode ✅",
])
def test_every_written_value_reads_back_identically(tmp_path, value):
    p = str(tmp_path / ".env")
    envfile.set_value(p, "K", value)
    assert envfile.read_value(p, "K") == value


@pytest.mark.parametrize("value", ["a\nb", "a\rb", "a\0b"])
def test_values_that_would_inject_lines_are_refused(tmp_path, value):
    p = str(tmp_path / ".env")
    with pytest.raises(ValueError):
        envfile.set_value(p, "K", value)
    assert not os.path.exists(p)


def test_invalid_key_is_refused(tmp_path):
    with pytest.raises(ValueError):
        envfile.set_value(str(tmp_path / ".env"), "BAD KEY", "1")


def test_set_value_keeps_other_lines_and_replaces_in_place(tmp_path):
    p = tmp_path / ".env"
    p.write_text("# top\nA=1\n\nexport B=2\nA=dup\n", encoding="utf-8")
    envfile.set_value(str(p), "B", "new")
    envfile.set_value(str(p), "C", "3")
    assert p.read_text(encoding="utf-8") == "# top\nA=1\n\nB=new\nA=dup\nC=3\n"


def test_set_value_creates_the_file_and_directory(tmp_path):
    p = tmp_path / "nested" / ".env"
    envfile.set_value(str(p), "A", "1")
    assert p.read_text(encoding="utf-8") == "A=1\n"
    assert [f.name for f in p.parent.iterdir()] == [".env"]      # no temp file left behind


def test_set_value_on_a_bom_file_does_not_corrupt_the_first_key(tmp_path):
    p = tmp_path / ".env"
    p.write_bytes(b"\xef\xbb\xbfFIRST=1\n")
    envfile.set_value(str(p), "FIRST", "2")
    assert envfile.read(p) == {"FIRST": "2"}


# ── the three former parsers now agree ──────────────────────────────────────

def test_config_loader_the_settings_reader_and_the_writer_agree(tmp_path):
    env = tmp_path / ".env"
    env.write_bytes(b'\xef\xbb\xbfexport LIFEOPS_T1="quoted value"\nLIFEOPS_T2=plain\n# LIFEOPS_T3=hidden\n')
    assert core._env_value(str(env), "LIFEOPS_T1") == "quoted value"
    assert core._env_value(str(env), "LIFEOPS_T3") == ""
    settings._set_env(str(env), "LIFEOPS_T2", " spaced ")
    assert core._env_value(str(env), "LIFEOPS_T2") == " spaced "
    from lifeops import config
    loaded = config.load_env(env, environ={})
    assert loaded["LIFEOPS_T1"] == "quoted value"
    assert loaded["LIFEOPS_T2"] == " spaced "
    assert "LIFEOPS_T3" not in loaded


def test_config_loader_does_not_override_the_real_environment(tmp_path):
    from lifeops import config
    env = tmp_path / ".env"
    env.write_text("LIFEOPS_T9=file\n", encoding="utf-8")
    assert config.load_env(env, environ={"LIFEOPS_T9": "real"})["LIFEOPS_T9"] == "real"


def test_no_other_module_parses_env_lines():
    hits = []
    for dirpath, dirnames, files in os.walk(os.path.join(REPO, "lifeops")):
        dirnames[:] = [d for d in dirnames if d != "__pycache__"]
        for f in files:
            if f.endswith(".py") and f != "envfile.py":
                text = open(os.path.join(dirpath, f), encoding="utf-8").read()
                if re.search(r"""split\(\s*["']=["']|partition\(\s*["']=["']|startswith\(\s*key\s*\+\s*["']=""", text):
                    hits.append(f)
    assert not hits, hits
