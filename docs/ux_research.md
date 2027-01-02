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
- **Customize Today:** reorder and hide sections, possibly reusing the
  scheduled widgets' blocks and conditions.
