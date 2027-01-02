import json

import pytest

from lifeops.board import Board


@pytest.fixture
def sent():
    return []


@pytest.fixture
def board(local_kv, sent):
    return Board(local_kv, lambda payload: sent.append(json.loads(json.dumps(payload))) or True)


def test_every_change_pushes_the_whole_set_with_a_later_stamp(board, sent):
    assert board.set_card("bus", "Bus", ["in 5 min"])
    assert board.set_card("door", headline="Open")
    assert board.remove_card("bus")
    assert [sorted(p["cards"]) for p in sent] == [["bus"], ["bus", "door"], ["door"]]
    assert sent[0]["at"] < sent[1]["at"] < sent[2]["at"]
    assert board.snapshot() == sent[2]
    assert not board.remove_card("bus")
    assert len(sent) == 3


def test_an_expired_card_is_left_out(board, sent):
    board.set_card("soon", ttl_seconds=60)
    assert "soon" in board.snapshot()["cards"]
    assert board.snapshot(now_ms=board.snapshot()["at"] + 61_000)["cards"] == {}


def test_a_notification_travels_with_the_cards_and_is_not_kept(board, sent):
    board.set_card("bus", "Bus")
    assert board.notify("Leave now", "Traffic", "leave")
    assert sent[-1]["notify"] == {"title": "Leave now", "text": "Traffic", "key": "leave"}
    assert sent[-1]["at"] > sent[0]["at"]
    assert "notify" not in board.snapshot()


@pytest.mark.parametrize("change", [
    lambda board: board.set_card(" "),
    lambda board: board.set_card(None),
    lambda board: board.set_card("k", lines="abc"),
    lambda board: board.set_card("k", lines=[1]),
    lambda board: board.set_card("k", ttl_seconds=-1),
    lambda board: board.set_card("k", ttl_seconds=True),
    lambda board: board.set_card("k", lines=["x" * 300] * 20),
    lambda board: board.notify(""),
])
def test_what_cannot_be_sent_is_refused_and_not_stored(board, sent, change):
    with pytest.raises(ValueError):
        change(board)
    assert board.snapshot()["cards"] == {}
    assert sent == []


def test_a_failed_send_keeps_the_card(local_kv):
    def fail(payload):
        raise RuntimeError("offline")

    board = Board(local_kv, fail)
    assert board.set_card("bus") is False
    assert "bus" in board.snapshot()["cards"]
