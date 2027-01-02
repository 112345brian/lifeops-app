# News Widget Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Headlines (Kagi News or any chosen feed) in a News widget and a Combo cell, with muted words, and news settings synced between phone and desktop.

**Architecture:** Selection and sync rules are pure Kotlin in `shared` beside the existing briefing code. The phone keeps fetched items in their own store, refreshed by the existing `LifeOpsComputeWorker`. News settings travel in the existing operation log, like scheduling hours.

**Tech Stack:** Kotlin, Jetpack Glance, Compose (settings, previews), WorkManager, JUnit 4, Robolectric.

**Spec:** `docs/superpowers/specs/2027-01-01-news-widget-design.md`

## Global Constraints

- Headlines: articles from the last 36 hours (`DAILY_AGE`), one from each source in turn.
- Refresh when over two hours old, only while a News widget or cell is placed. No AI calls.
- A failed refresh keeps what was there.
- Muted words match whole words, ignoring case, in title or summary; blank entries ignored.
- Combo cell is off until turned on; placed widgets must not change.
- A smaller widget shows fewer headlines, never smaller text. Follow `android/CLAUDE.md`.
- Feed addresses are sent only with a sync key that encrypts. API keys and delivery settings stay on their device.
- Before changing a shared signature, grep every caller and fake (`makeBriefing`, `comboCells`, `TaskSync.sync`, every `when` over `WidgetSection`).
- Commands run from `android/`. Commit at the end of each task with the attribution line. Do not push.

## Review Focus

- A config saved before this change does not list `NEWS`: the cell must stay off (test in Task 5).
- A muted entry such as `C++`, `AI` or `über`: literal, whole-word, Unicode; `AI` does not hide "rain" (Task 1).
- A feed removed on one device while the other is offline must not come back (Task 3).
- One source down while others answer: its earlier headlines stay until they age out (Task 2).
- A headline link that no app can open, or that is not `http(s)`, must not crash the widget host (Task 4).

---

### Task 1: Muted words

**Files:**
- Modify: `shared/src/jvmSharedMain/kotlin/com/lifeops/briefing/daily/Sources.kt`, `DailyBriefing.kt`, `DailyBriefingView.kt` (`NewsSettingsView`)
- Create: `.../daily/Muting.kt`
- Test: `shared/src/jvmSharedTest/kotlin/com/lifeops/briefing/daily/MutingTest.kt`

**Interfaces:**
- Produces: `NewsSettings.muted: Set<String>` (trimmed, lowercased, JSON key `muted`); `fun NewsSettings.mute(text: String): NewsSettings`, `fun NewsSettings.unmute(word: String): NewsSettings`; `fun unmuted(items: List<NewsItem>, muted: Set<String>): List<NewsItem>`.

- [ ] **Step 1: Write failing tests**

```kotlin
private fun item(title: String, summary: String = "") = NewsItem("s", "S", title, "https://e.com/$title", null, summary)

@Test fun wholeWordsIgnoringCaseInTitleOrSummary() {
    val items = listOf(item("AI rules pass"), item("Heavy rain"), item("Budget", "New ai tools"))
    assertEquals(listOf("Heavy rain"), unmuted(items, setOf("ai")).map { it.title })
}
@Test fun phrasesAndSymbolsAreLiteral() {
    val items = listOf(item("Learning C++ today"), item("Über strike"), item("The World Cup"), item("World news cup"))
    assertEquals(listOf("World news cup"), unmuted(items, setOf("c++", "über", "world cup")).map { it.title })
}
@Test fun blankIsIgnoredAndSettingsRoundTrip() {
    val s = NewsSettings().mute("  ").mute(" Crypto ")
    assertEquals(setOf("crypto"), NewsSettings.fromJson(s.toJson()).muted)
    assertTrue(s.unmute("crypto").muted.isEmpty())
}
```

Plus `mutedStoriesLeaveTheDigestButStayInHistory`: `makeBriefing` with a fake `NewsReader`; the muted title is in neither `briefing.news` nor `briefing.weekly`, and is in `Made.history`.

- [ ] **Step 2:** `./gradlew :shared:desktopTest --tests '*MutingTest'` fails to compile.
- [ ] **Step 3:** Implement. Boundaries are `(?<![\p{L}\p{N}])` and `(?![\p{L}\p{N}])` around `Regex.escape(word)`, ignoring case. In `makeBriefing`, filter only what goes into `digest`, for both daily and weekly.
- [ ] **Step 4:** Add a "Muted words" section to `NewsSettingsView`: text field, Add button, each word with Remove (48dp targets).
- [ ] **Step 5:** `./gradlew :shared:desktopTest` passes. Commit `feat: mute words in the news`.

### Task 2: Headline selection

**Files:**
- Modify: `.../daily/Sources.kt`, `DailyBriefingView.kt`
- Create: `.../daily/Headlines.kt`
- Test: `.../jvmSharedTest/.../daily/HeadlinesTest.kt`

**Interfaces:**
- Consumes: `unmuted`, `freshItems`, `fetchNews`, `historyToJson`/`historyFromJson`.
- Produces:
  - `NewsSettings.widgetSources: Set<String>?` (null means the briefing's; JSON key `widgetSources`)
  - `fun NewsSettings.widgetFeeds(): List<NewsSource>`
  - `data class HeadlineCache(val items: List<NewsItem> = emptyList(), val sourceIds: Set<String> = emptySet(), val fetchedAt: Instant? = null)` with `toJson()` and `fromJson(String?)`
  - `fun HeadlineCache.due(settings: NewsSettings, now: Instant): Boolean`
  - `fun HeadlineCache.refreshed(settings: NewsSettings, reader: NewsReader, now: Instant): HeadlineCache` (blocks)
  - `fun headlines(cache: HeadlineCache, settings: NewsSettings, now: Instant): List<NewsItem>`

- [ ] **Step 1: Write failing tests** (`NOW` fixed; `at(source, hoursAgo)` builds an item)
  - `sourcesTakeTurns`: three BBC items 1–3h old and one Kagi item 20h old give outlets `BBC, Kagi News, BBC, BBC`.
  - `oldAndMutedAreLeftOut`: a 37h item and a muted one are absent.
  - `widgetSourcesOverrideTheBriefing`: `widgetSources = setOf("kagi")` gives `widgetFeeds().map { it.id } == listOf("kagi")` though Kagi is off for the briefing.
  - `dueAfterTwoHoursOrNewSources`: not due at 1h59m, due at 2h, due at 1m when the widget sources differ from `sourceIds`.
  - `aDownSourceKeepsItsHeadlines`: one reader call throws; that source's old items remain, the others are replaced, `fetchedAt == NOW`.
  - `everythingDownChangesNothing`: result equals the old cache.
  - `brokenCacheIsEmpty`: `HeadlineCache.fromJson("{")` equals `HeadlineCache()`.
- [ ] **Step 2:** `./gradlew :shared:desktopTest --tests '*HeadlinesTest'` fails.
- [ ] **Step 3:** Implement. Keep at most 30 items per source, unmuted filtering applied only in `headlines`.
- [ ] **Step 4:** In `NewsSettingsView` add "Widgets use the briefing's sources" (switch, on when null); off shows one switch per source.
- [ ] **Step 5:** Tests pass. Commit `feat: choose headlines for widgets`.

### Task 3: Sync news settings

**Files:**
- Create: `shared/.../sync/NewsOps.kt`, `shared/.../daily/NewsSync.kt`
- Modify: `daily/Sources.kt`, `daily/DailyBriefingView.kt`, `sync/TaskOps.kt` (`checked`), `sync/TaskSyncState.kt` (`FORMAT = 6`), `sync/Firestore.kt` (`create`), `app/.../TaskSync.kt`, `app/.../DailyBriefingPhone.kt`, `desktop/.../TaskStore.kt`, `desktop/.../DailyBriefingPage.kt`
- Test: `shared/src/jvmSharedTest/.../sync/NewsSyncTest.kt`, plus the existing `TaskSync` and `TaskStore` tests

**Interfaces:**
- Produces:
  - `const val NEWS_ID = "news"`, `internal const val NEWS_KEY = "n:"`
  - `fun newsValues(ops: Collection<TaskOp>): Map<String, HourValue>` (same ordering as `hourValues`)
  - `NewsSettings.syncOn: Boolean = true`, `NewsSettings.stamps: Map<String, Long>`
  - `fun NewsSettings.stamped(previous: NewsSettings, now: Long): NewsSettings`
  - `data class NewsSynced(val settings: NewsSettings, val ops: List<TaskOp>)`
  - `fun syncNews(settings: NewsSettings, log: Collection<TaskOp>, device: String): NewsSynced`
  - `interface NewsFile { fun update(change: (NewsSettings) -> NewsSettings) }`, implemented by both stores under a lock

**Rules.** Keys: `on:<sourceId>` = `1`/`0`, `feed:<url>` = name, `mute:<word>` = `1`, `widgets` = ids joined by `\n`, `weekly` = day number. An empty value means removed or back to default. Only choices that differ from the default, or have a stamp, are sent. An unstamped choice counts as time 1. Send mine when it is newer than the log's value or the log has none; take the log's value when its time is at least mine. `stamped` uses `max(now, oldStamp + 1)`. `syncOn == false` returns the settings untouched and no ops.

- [ ] **Step 1: Write failing tests**
  - `firstSyncCombinesFeedsAndMutedWords`
  - `laterChangeWins` (same source switched both ways)
  - `untouchedDefaultNeverOverrides`
  - `removedFeedStaysRemoved`: A and B share a feed, A removes it, B syncs later; neither has it.
  - `switchOffSendsAndTakesNothing`
  - `opsSurviveParseAndMakeNoTask`: `parseOps(ops lines)` keeps `n:` fields; `materialize(ops)` is empty.
  - In the Firestore test with no cipher: `feedAddressesNeverLeaveUnencrypted`: no uploaded line contains `feed:` or `added:`.
- [ ] **Step 2:** `./gradlew :shared:desktopTest --tests '*NewsSyncTest'` fails.
- [ ] **Step 3:** Implement `NewsOps.kt`, `NewsSync.kt`, the `checked` branch (`NEWS_KEY` is text) and the `FORMAT` bump, noting in its comment that 6 rereads news settings older versions dropped.
- [ ] **Step 4:** In `Firestore.create`, without a cipher also drop news ops whose key or value contains `feed:` or `added:`.
- [ ] **Step 5:** Wire the phone: `TaskSync.sync`/`apply` take `news: NewsFile? = null` (as `costs`), merge the ops into `before`, save the settings. Wire the desktop: `TaskStore` takes a `NewsFile?` and does the same inside `take`. Both stores' `save` calls `stamped`.
- [ ] **Step 6:** Add the "Sync news settings" switch. Desktop `DailyBriefingPage` re-reads settings after a sync; phone page re-reads on resume.
- [ ] **Step 7:** `./gradlew :shared:desktopTest :app:testDebugUnitTest :desktop:test` passes. Commit `feat: sync news settings between phone and computer`.

### Task 4: News widget

**Files:**
- Create: `app/.../news/NewsWidget.kt`, `app/.../news/NewsRefresh.kt`, `app/src/main/res/xml/news_widget_info.xml`, `res/layout/widget_preview_news.xml`
- Modify: `AndroidManifest.xml`, `res/values/strings.xml`, `LifeOpsComputeWorker.kt`, `ui/DailyBriefingSettings.kt`
- Test: `app/src/test/kotlin/com/lifeops/briefing/news/NewsWidgetTest.kt`

**Interfaces:**
- Consumes: Task 2.
- Produces: `internal object HeadlineStore { fun read(context): HeadlineCache; fun write(context, cache) }`; `internal suspend fun refreshHeadlinesIfDue(context: Context, placed: Boolean = newsPlaced(context), reader: NewsReader? = null, now: Instant = Instant.now())`; `internal fun headlineRows(heightDp: Float, fontScale: Float): Int`; `internal fun openStory(url: String): Intent?`

- [ ] **Step 1: Write failing tests**
  - `nothingIsFetchedWithoutAPlacedWidget` (reader fails the test if called)
  - `rowsFollowHeight`: never below 1; 110dp gives fewer than 250dp; `fontScale = 2f` gives no more than `1f`.
  - `onlyWebLinksOpen`: `openStory("javascript:alert(1)")` and `openStory("file:///x")` are null.
  - `emptyStates`: Glance test shows "Turn on a news source" with none on, "Nothing new" with none left.
- [ ] **Step 2:** `./gradlew :app:testDebugUnitTest --tests '*NewsWidgetTest'` fails.
- [ ] **Step 3:** Implement. `NewsWidget` is its own `GlanceAppWidget` (`SizeMode.Exact`) like `BoardWidget`; title and source on each row; tap via `actionStartActivity(openStory(url))`. Receiver `onEnabled` calls `schedulePeriodic` and `enqueueOnce`.
- [ ] **Step 4:** Call `refreshHeadlinesIfDue` in the worker beside `runDailyBriefingIfDue`, catching failures. Saving news settings redraws the widgets and calls `enqueueOnce`.
- [ ] **Step 5:** XML: 4x2 default (`minWidth` 250dp, `minHeight` 110dp), resizable down to 110x40dp. Add the credit line "Kagi News: AI-written summaries, CC BY-NC 4.0" to the news settings.
- [ ] **Step 6:** Tests pass. Commit `feat: add a News widget`.

### Task 5: Combo cell

**Files:**
- Modify: `shared/.../data/WidgetDisplayConfig.kt`, `app/.../WidgetComboLayout.kt`, `WidgetCombo.kt`, `WidgetPreview.kt`, `WidgetConfigActivity.kt`, `BriefingWidget.kt`, and each exhaustive `when` over `WidgetSection`
- Test: `WidgetDisplayConfigTest.kt`, `app/src/test/.../WidgetLayoutModelTest.kt`

**Interfaces:**
- Consumes: `headlines`, `HeadlineStore`, `openStory`.
- Produces: `WidgetSection.NEWS`; `ComboCell.headline: NewsItem?`; `comboCells(..., temperatureF: Int?, headline: NewsItem? = null)`.

- [ ] **Step 1: Write failing tests**
  - `newsIsHiddenInEveryDefault`: `default()`, `comboGrid()`, `strip()` and every `singleStat(other)` hide `NEWS`.
  - `savedConfigFromBeforeNewsKeepsItHidden`: JSON whose `sectionOrder` and `hiddenSections` lack `NEWS` parses with `NEWS` hidden.
  - `turnedOnNewsStaysOnAfterSaving` (round trip)
  - `newsCellOnlyWithAHeadline`: enabled and `headline = null` gives no cell.
- [ ] **Step 2:** `./gradlew :shared:desktopTest :app:testDebugUnitTest` fails.
- [ ] **Step 3:** Implement. In `fromJson`, a persisted order without `NEWS` adds it to hidden. Add it to `COMBO_GRID_SUPPORTED_SECTIONS` only; label "Top headline", not listed for non-combo widgets. The cell shows the source and up to as many title lines as fit; `newsPlaced` also counts Briefing widgets with `NEWS` enabled.
- [ ] **Step 4:** Tests pass. Commit `feat: show the top headline in the Combo widget`.

### Task 6: Check on a device

- [ ] **Step 1:** `./gradlew :shared:desktopTest :app:testDebugUnitTest :desktop:test :app:assembleDebug` passes.
- [ ] **Step 2:** On a phone or emulator home screen: add News, resize smallest to largest, tap a headline, enable the Combo cell, mute a word, go offline and confirm headlines stay. Check a previously placed Combo widget is unchanged. Screenshot each.
- [ ] **Step 3:** With a paired desktop, mute a word on each and confirm both appear on both. Report anything that could not be run.
- [ ] **Step 4:** Add a `changelog.d` entry in the repo's existing format and commit.
