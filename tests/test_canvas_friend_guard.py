"""Canvas-created tasks are never friend hangouts, even when the citation
contains a FRIEND_NAMES word. The guard used to key on an `M03: Read ` title
prefix that canvas_tasks stopped emitting (titles are now `Read {author}, ...`
with the module in notes), so it silently went dead."""
from lifeops import config, gather, runner

READING_NOTES = ("Module: M12\nIntroduction to Statistical Learning — by James, G.\n"
                 "Type: accessible_chapter\n\n[canvas-ref: reading:71fa80674ce87666]")


SOCIAL = config.load_social_settings({"FRIEND_NAMES": "James", "FRIENDS_TASK": "Friends",
                                      "PARTNER_TASK": "Partner time"})
NAMES = SOCIAL.friend_names


def test_current_format_reading_is_not_a_friend_hangout():
    assert not gather._is_friend_hangout("Read James, Introduction to Statistical Learning",
                                         READING_NOTES, friend_names=NAMES)


def test_legacy_title_format_reading_is_still_guarded():
    assert not gather._is_friend_hangout("M03: Read James, Some Title", "Module: M03", friend_names=NAMES)


def test_canvas_assignment_with_friend_word_is_not_a_hangout():
    assert not gather._is_friend_hangout("Discuss with friends: paper",
                                         "Module: M02\n\n[canvas-ref: assignment:1359099]", friend_names=NAMES)


def test_real_friend_hangouts_still_match():
    assert gather._is_friend_hangout("Dinner with James", None, friend_names=NAMES)
    assert gather._is_friend_hangout("Friends", None, friend_names=NAMES)


def test_completing_a_canvas_reading_is_not_logged_as_friends():
    assert runner._classify("Read James, Introduction to Statistical Learning",
                            READING_NOTES, social=SOCIAL) != "friends"
