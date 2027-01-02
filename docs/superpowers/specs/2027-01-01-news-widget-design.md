# News on the home screen

Status: approved 2027-01-01.

## Intent

Read Kagi News, and any other chosen source, at a glance inside LifeOps
instead of in a separate app, without topics you do not want.

The briefing already reads feeds, including Kagi News (US), off by default.
No widget shows them, nothing can be muted, and they are read once a day or
on Refresh.

## Goals

- A resizable **News** widget: headlines with their source; a tap opens the story.
- A **news cell** in the Combo widget: the top headline; a tap opens it.
- **Muted words** that hide matching stories in the widgets and the briefing.
- Headlines no more than about two hours behind the feed.

Not goals: an in-app reader, Kagi's preset filters or settings sync, AI calls
for the widget, changes to how placed widgets look today.

## Approaches

- **Chosen: both surfaces.** A separate widget has room; a Combo cell saves
  home screen space. Costs more to build and test.
- Own widget only: less work, takes its own space.
- Combo cell only: room for about one headline.

## Design

**Headlines.** Kept apart from the daily briefing, so refreshing them never
reruns the AI digest or changes the week's history. Reuses the existing feed
reading. The existing background worker refreshes them when they are over two
hours old and a news widget or cell is placed. Only articles from the last 36
hours, one from each source in turn, so a busy feed cannot bury Kagi, which
publishes far less often. A failed refresh keeps what was there.

**Sources.** The news settings gain a choice of which sources feed the
widgets. It starts as "the same as the briefing". Kagi News only is one choice
away. Other Kagi categories can be added as feeds by address.

**Muted words.** One list in the news settings. A word or phrase matches whole
words, ignoring case, in a story's title or summary. Blank entries are ignored.
Applied before the briefing groups stories and before the widgets show them.

**News widget.** Shows as many headlines as fit; a smaller widget shows fewer,
never smaller text. With no source on it says to turn one on; with nothing
left to show it says there is nothing new.

**Combo cell.** A new section, off until turned on in the widget's setup, so
existing Combo and Strip widgets do not change. Hidden when there is no
headline.

**Sync.** News settings sync between phone and desktop by default, over the
existing computer sync, the way scheduling hours do: sources, added feeds, the
widget sources, muted words and the weekly day. A "Sync news settings" switch,
on by default, lets a device keep its own. On first sync both devices' feeds and
muted words are combined; for the same setting the later change wins, and an
untouched default never overrides a choice. Feed addresses are only sent with a
sync key that encrypts. API keys and the phone's delivery settings stay on their
device. Headlines are not synced: each device reads the feeds itself. The
widgets are phone only.

**Credit.** Kagi's summaries are CC BY-NC 4.0. Headlines name their source, and
the news settings carry the same credit line the briefing shows.

## Testing

Unit tests for muting, source turn-taking, the two-hour rule, failed refreshes
older saved widget settings, and sync: first
merge, later change wins, the switch off, and a device on an older version. Both widgets checked on the home screen, not
only in the setup preview.

## Left to the builder

Storage, widget sizes and typography, following `android/CLAUDE.md`.
