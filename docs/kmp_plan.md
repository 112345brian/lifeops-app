# Kotlin Multiplatform plan (android/ only)

Status: proposed, no code changed. Python is out of scope.

## Baseline

`:app:testDebugUnitTest` (495 tests in 29 suites, 0 failures) and
`:app:assembleDebug` pass on `aa71671`. They need JDK 17
(`~/tools/jdk-17.0.21.1+2`; the system `JAVA_HOME` is a JRE) plus the gitignored
`local.properties` and `app/google-services.json`.

## What is in android/

Paths are relative to `app/src/main/kotlin/com/lifeops/briefing/`.

| Group | Files | Where it goes |
|---|---|---|
| Rules | `Routine`, `LifeScript`, `ChoreSchedule`, `SocialSchedule`, `MealSchedule`, `YnabEngine`, `DeadlineRisk`, `Attention` | Shared, move as is |
| Rules tied to storage | `GymSchedule`, `GymPlanCycle`, `ChoreCycle` | Shared, after Room is shared |
| State shapes | `data/BriefingState`, `data/NextTasksState`, `data/WidgetDisplayConfig`, `data/RoutineDefaults` | Shared |
| Database | `data/` entities, DAOs, `LifeOpsDatabase` | Shared with Room KMP; each platform builds it |
| API clients | `FlowSavvyClient`, `AnthropicClient` | Shared |
| API code using Android types | `SimpleHttp`, `YnabWrite`, `YnabRefresh`, `WeeklyDigest` | Shared, with small interfaces for logging, settings and URL building |
| Screens | `ui/` Today, Attention, Routines, History, System, Theme | Shareable once they stop taking `Context` |
| Widget | `BriefingWidget*`, `Widget*`, the `*Action` files, `res/` | Android only |
| Background work | `LifeOpsComputeWorker` shell, the other workers, `YnabRefreshWork` | Android only (the tick logic inside can be shared) |
| Push | `BriefingFcmService`, `RegisterTokenWorker` | Android only |
| Security | `WidgetConfigStore`, `BiometricGate` | Android only, behind a settings interface |
| Other phone only | `LocationReporter`, `PhoneWeather`, `OnDeviceSystemHealth`, `SettingsActivity`, `PanelActivity`, `MainActivity` | Android only |

## Approach

- New module `android/shared`, using `com.android.kotlin.multiplatform.library`
  (required with Android Gradle Plugin 9).
- Source sets: `commonMain` ← `jvmSharedMain` ← `androidMain`, `desktopMain`.
  Both targets are JVMs, so `java.time`, `HttpURLConnection` and `org.json` stay
  in `jvmSharedMain`. No rewrite to kotlinx-datetime, Ktor or
  kotlinx-serialization. The cost: an iOS or web target would need that rewrite.
- Package names and every class Android stores by name (widget receivers,
  workers, FCM service, activities) stay the same, so placed widgets and queued
  work survive an update.
- The database keeps its file name, version 3 and schema. No data migration.

## Steps

Each step ends with the tests and a debug build passing, and a local commit.
Before changing a shared signature: list the callers and test their use of it.

1. Add the empty `shared` module and make `app` depend on it.
2. Move the pure rules and their tests.
3. Move the state shapes. Run their tests on both targets: desktop needs the
   Maven `org.json`, which differs from Android's on things like JSON null.
4. Move `FlowSavvyClient` and `AnthropicClient`, then the rest of the API code
   behind the small interfaces.
5. Move Room, with a test that opens a version 3 database written by today's app.
   This is the riskiest step for the phone.
6. Move the gym and chore cycles and the pure part of the compute tick.
7. If confirmed, add `android/desktop` (Compose Multiplatform) and move the
   screens it needs.

Check on the phone after steps 1, 5 and 7: install over the current app and look
at the widget, History and one compute tick. Unit tests do not cover that.

## Desktop app (needs a decision)

Recommended first version: Today, Attention and Routines, reading FlowSavvy and
YNAB, plus ticking off a task on request. No background writes, no gym
log/skip/block. Secrets go in Windows Credential Manager, not a plain file.

## Phone and desktop writing the same thing

Rule: **the phone is the only automatic writer.**

Why it matters: the chore cycle remembers what it has handled in the local
database only. A desktop with an empty database would treat every completed
`[cycle:Nd]` task FlowSavvy returns as new, and create its next occurrence again.

| Write | State today | Risk with two devices | Handling |
|---|---|---|---|
| Chore next occurrence | local database | duplicate tasks | phone only |
| Gym scheduling | FlowSavvy, plus local history and blocked days | desktop plans without the phone's logs | phone only |
| YNAB approve, categorize, cover | local "ran today" date | the two overwrite each other's budget amounts | phone only |
| Weekly digest | local key | paid twice | phone only |
| Gym log, skip, block day | local database only | the other device never sees it | not on desktop |
| Complete a task | FlowSavvy | harmless to repeat | both |

Enforced in code, not by memory: the write cycles live in a source set or module
the desktop app does not depend on, so calling one from desktop fails to compile,
with a test that fails if that dependency is ever added.

Later, if the desktop should log gym sessions or write on its own, the two need
one shared store for history and handled ids. That is a separate design.
