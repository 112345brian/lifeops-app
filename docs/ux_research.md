# UX research: Today and widgets

Read this before changing what Today or a widget shows. Gathered 2027-01-01.
Where a claim rests on little, it says so.

## Rules we follow

- **No text that explains what is already visible.** A tile's label and value
  carry it. Cut legends, "4 to go" beside "0/4", and form subtitles. Keep
  warnings for destructive actions, privacy notes, licence credits and errors
  that say what to do.
- **Show a quantity as a shape you can count or compare.** Gym is one block (or
  ring arc) per session in the target, up to ten; past that, an unbroken bar.
  Use the same shape on Today, every widget size and the widget preview.
- **Say how old a figure is only once it is stale** (two hours,
  `STALE_THRESHOLD_MINUTES`).
- **One dominant answer first.** The yellow sign.
- **A small size shows less, not smaller.** See `android/CLAUDE.md`,
  "Information density".

## Sources and what each supports

| Source | What it supports | Strength |
|---|---|---|
| [Oura app redesign, Webby winner 2026](https://winners.webbyawards.com/2026/apps-software-immersive/consumer-apps/health-wellness-fitness/373483/a-more-intuitive-oura-app), also [Best User Interface](https://winners.webbyawards.com/winners/apps-software-immersive/app-excellence/best-user-interface); [Oura's own description](https://ouraring.com/blog/new-oura-app-experience/) | Today leads with the most timely thing and changes through the day | The award is real; that this is why it won is our reading |
| [NN/g, dashboards and preattentive processing](https://www.nngroup.com/articles/dashboards-preattentive/) | People judge length quickly and accurately | Solid, but it compares chart encodings, not blocks against a fraction |
| [Apple HIG, widgets](https://developer.apple.com/design/human-interface-guidelines/widgets) | Balance density: sparse seems pointless, dense is not glanceable. Small sizes show one thing | Platform guidance |
| [Android canonical widget layouts](https://developer.android.com/design/ui/mobile/guides/widgets/layouts) | Decide what to hide first as a widget shrinks | Platform guidance |
| [Pace](https://apps.apple.com/app/id6760937305) and similar budget apps | Compare spending with the time left in the period | App store descriptions only |

The mockup `design/mockups/today-directions.html` names further models: Flighty
(signage), Tide Guide (charts), Gentler Streak (compare you with yourself),
Copilot Money. Those were not re-checked here.

## Not found

- No study comparing segments or bars with a plain fraction. The gym blocks are
  our own design call.
- No 2026 Webby finance winner to copy for the money tile.

## Open ideas, not built

- **Spending pace:** a bar for money left with a tick for how much of the month
  is left. Needs a monthly total, which the Today tile does not have.
- **Customize Today:** built, see "Editing Today". It reuses the
  scheduled widgets' blocks and conditions.

## One screen, several domains

Surveyed 2027-01-01 from vendor help pages, reviews and design guides. Nobody's
ranking logic is published, and no usability study turned up.
`docs/similar_apps.md` has the earlier per-app notes.

| Pattern | Who does it |
|---|---|
| Everything with a time shares one list, sorted by time; habits get their own section under it | [TickTick](https://tidbits.com/2025/08/14/ticktick-provides-a-focused-daily-task-list-and-more/) |
| A few large slots and a few small metric slots; the user picks what fills them, the rest goes to another page | [Garmin Connect](https://www.dcrainmaker.com/2024/01/garmin-connect-mobile-revamp-walk-through.html) |
| Context picks what surfaces (time, place, activity); pinned items stay above suggestions | [Apple Smart Stack](https://support.apple.com/guide/watch/apdecf142fb9), [MacStories on watchOS 11](https://www.macstories.net/stories/watchos-11-the-macstories-review/2/) |
| The user switches each source on or off for a daily brief | [Samsung Now Brief](https://www.samsung.com/uk/support/mobile-devices/how-to-set-up-and-use-now-brief-on-your-samsung-galaxy-device/) |
| A module with nothing to act on is not shown | [OVO design system](https://design.ovo.com/latest/ovo-app/app-overview/home-T7O1L3aR-T7O1L3aR), [Home Assistant conditional cards](https://contributors.home-assistant.io/design/dashboards/conditional-card/) |
| One lead item above the rest | Oura, above |

### What this means for the Overview

The screen first called Today.

Built on `feat/today-board`:

1. The lead item (the yellow sign).
2. Not a task list: work overdue, due, short or tight, planned today, or long
   enough that it has to be started (two hours a day of one task, less under a
   lower daily maximum); the next task and event; important ones. The rest is on
   the Tasks page.
3. Routines as one compact row each, not a card each; only those due, and the
   gym tile only while a session is due. The Routines page has the rest.
4. Small tiles (money, gym) that the user picks and orders.
5. Anything with nothing to act on is hidden; a pinned item never is.

## Editing Today

Checked 2027-01-01, from search results rather than a full read of each source.

- Reordering needs a way without dragging. Step-by-step up and down buttons satisfy it
  ([WCAG 2.5.7](https://www.w3.org/WAI/WCAG22/Understanding/dragging-movements),
  [G219](https://w3c.github.io/wcag/techniques/general/G219)). A drag handle is an extra.
- Undo is preferred to a confirmation where a change can be reversed
  ([WCAG G210](https://www.w3.org/WAI/WCAG22/Techniques/general/G210.html)).
- The entry to editing sits at the foot of the screen, as Garmin Connect's
  ["Edit Home"](https://www8.garmin.com/manuals/webhelp/GUID-D3BE589F-1A6C-4B6F-9ABC-07DB9AA6C739/EN-US/GUID-33E5BD92-FD31-4EDA-ADD1-73BA64AC0AA6.html) does.
- Offer a few likely block types first and the rest on request
  ([NN/g, progressive disclosure](https://www.nngroup.com/articles/progressive-disclosure/)).
- Many people never customise, so the default has to be good on its own
  ([NN/g, customization](https://www.nngroup.com/articles/customization-of-uis-and-products/)).
- No live preview while editing: nothing authoritative turned up either way, so it was left out.
