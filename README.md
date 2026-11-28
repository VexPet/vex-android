# Vex (Android)

Phone-only Vex: native Kotlin, no AndroidX UI libs, minSdk 31, target 36. Package `app.vex.pet`.

- `OverlayService`: floating squid (SYSTEM_ALERT_WINDOW + specialUse foreground service), hover bob, zero-g drift (`Drift`), drag, tap to open, long-press to TALK. Hidden while the care screen is in front.
- `MainActivity`: care screen (stats, chat, notes, more) with a compact layout when the height is under 600dp (cover screen).
- `VoiceController` + `TalkWindow`: 30 s TALK, ends after 2.5 s of silence once speech is heard, or on a second tap. Segments split on pauses and "then". Prefers the on-device recogniser and falls back to the system recogniser if the on-device language pack is missing.
- `NanoBrain`: Gemini Nano via ML Kit GenAI Prompt API (foreground only). `RuleBrain` is the offline fallback.
- `BackupCrypto` / `BackupManager` / `KeyVault`: PBKDF2-SHA256 (210k) + AES-256-GCM `.vexbak` files in Download/Vex/, keeps 7, daily auto-backup. The password is wrapped by an Android Keystore key.
- Sprites: `assets/sprites/<stage>/<pose>_NN_<l|r>.webp`, converted from the desktop squid set.

Build (signing secrets live outside the repo):

    ./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease \
      -PvexKeystoreProps=/workspace/vex-android-keys/keystore.properties

SDK: /workspace/android-sdk (local.properties). JDK 21. AGP 9.5.3, Kotlin plugin 2.4.10, Gradle 9.9.2 (wrapper).

## v1.1.0: online brain + ideas
- `Gemini.kt`: `GeminiClient` (REST `generateContent`, key in `x-goog-api-key` header only, models `gemini-3.5-flash-lite` then `gemini-3.1-flash-lite`), injectable `HttpTransport` (fake in tests), `OnlineBrain` (10 s deadline on a daemon thread, per-failure cool-downs, status line), `OnlineIdeaHelper`.
- Brain order: `OnlineBrain` (on + key + validated network) -> `NanoBrain` -> `RuleBrain`. `Brain.lastSource` names who answered.
- API key: AES-GCM wrapped by an Android Keystore key (`KeyVault`), never logged, never in backups. INTERNET + ACCESS_NETWORK_STATE are declared only for this.
- `Behavior.kt` / `Ideas.kt`: data-only self edits (persona, greeting, name, catchphrases, reply rules, allow-listed shortcuts, bounded stat tuning). `Validator` enforces schema/length limits, blocks links, persona topics (keys, permissions, network...), and non-allow-listed shortcut commands. `IdeaManager` keeps pending ideas + versioned history; approval is on-screen only; UNDO restores each edit's stored previous value. Vex's own suggestions are capped (3/day, >=8 chats apart, <5 pending).
- Tests: `GeminiTest.kt` (mock network), `IdeaTest.kt`.

## v1.2.0: utilities
- `TimeParse.kt` (natural times, phone time zone), `Planner.kt` (reminders, to-dos, check-in; planner.json, included in backups).
- `Alarms.kt`: AlarmManager scheduling (exact if allowed; otherwise a 10-min window alarm plus a doze-proof backup; receiver re-checks the planner so stale alarms are harmless), `ReminderReceiver` (notify, Snooze 10 min / Done), `BootReceiver` (boot, update, time/zone change). `Notify.kt`: framework notifications.
- `Utility.kt`: `UtilParser` (utility command names, plugged into `Commands.parse`), `Assistant` (pure handlers returning text + `PhoneAction`s), `AppMatcher`, `ShareText`. `PhoneActions.kt` runs actions in the activity; calls/texts/silent confirm on screen; calls and texts only open the dialer/SMS app pre-filled.
- `Calc.kt`: recursive-descent arithmetic (no eval), %, tip, AU GST, units (length/weight/volume/temp/speed/data), `Rates` (Frankfurter, no key, cached offline with date label).
- `Sheets.kt`: `QuickCaptureActivity` (long-press the overlay) and `ShareActivity` (ACTION_SEND text/image).
- Online brain: `OnlineIntentHelper` rewrites fuzzy requests into one canonical command line, which must parse to a utility command (never cancel-all, ideas, backup, rename...) before it runs. IDEAS shortcuts may chain only `UtilParser.SHORTCUT_SAFE` (no call/sms/volume/cancel).
- Tests: `UtilTest.kt` (fixed Sydney clock, mock HTTP).
