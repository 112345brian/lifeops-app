# Kotlin Multiplatform in android/

Status: built. Python was out of scope and is unchanged.

## Modules

| Module | Holds |
|---|---|
| `android/shared` | Rules, state shapes, the FlowSavvy/Anthropic/YNAB read clients, the FlowSavvy read model, the phone snapshot, and the Today, Attention and routine-card composables |
| `android/app` | Everything Android: widgets, workers, push, secret storage, the Room database, **every write cycle**, and the remaining screens |
| `android/desktop` | Compose desktop app. Depends on `shared` only |

`shared` source sets: `commonMain` ← `jvmSharedMain` ← `androidMain`,
`desktopMain`. Both targets are JVMs, so `java.time`, `HttpURLConnection` and
`org.json` stay. An iOS or web target would need them rewritten.

Class names Android stores (receivers, workers, services, activities) are
unchanged, so placed widgets and queued work survive an update. The database
was not moved or changed.

## Desktop

Today, Attention, Routines and ticking off a task. No background writes, no gym
logging. Run with `gradlew :desktop:run` (needs JDK 17).

Routines, history and gym sessions exist only in the phone's database, so the
phone writes a read-only `lifeops-snapshot.json` into a folder chosen in
Settings, such as one MEGA syncs. It holds task titles and money figures, no
passwords or tokens. It is written after a compute tick, only when a widget is
placed. The desktop reads it, fetches tasks from FlowSavvy itself, and keeps
the FlowSavvy token with Windows DPAPI.

## Phone and desktop writing the same thing

**The phone is the only automatic writer.** The chore cycle remembers what it
has handled in the phone's database only, so a second writer with an empty
database would create each chore's next occurrence again.

| Write | Where it may happen |
|---|---|
| Chore next occurrence, gym scheduling, weekly digest | phone |
| YNAB approve, categorize, cover | phone |
| Gym log, skip, block day | phone |
| Complete a task | both; repeating it is harmless |

The write cycles are in `app`, which `desktop` cannot import, and
`SingleWriterTest` fails if that dependency is added. A desktop that logs gym
sessions would need one shared store for history and handled ids first.

## Checking

```
gradlew :shared:desktopTest :shared:testAndroidHostTest :app:testDebugUnitTest :desktop:test :app:assembleDebug
```

Needs JDK 17 and the gitignored `local.properties` and
`app/google-services.json`. Unit tests do not cover widgets on a real launcher.
The Compose upgrade that came with this moved the phone's UI libraries to
runtime 1.12.1 and material3 1.4.0.
