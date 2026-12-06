# Vex (Android)

Phone-only Vex: native Kotlin, no AndroidX UI libs, minSdk 31, target 36. Package `app.vex.pet`.

- `OverlayService`: floating squid (SYSTEM_ALERT_WINDOW + specialUse foreground service), hover bob, zero-g drift (`Drift`), drag, tap to open, long-press to TALK. Hidden while the care screen is in front.
- `MainActivity`: care screen (stats, chat, notes, more) with a compact layout when the height is under 600dp (cover screen).
- `VoiceController` + `TalkWindow`: 30 s TALK, ends after 2.5 s of silence once speech is heard, or on a second tap. Segments split on pauses and "then". Prefers the on-device recogniser and falls back to the system recogniser if the on-device language pack is missing.
- `NanoBrain`: Gemini Nano via ML Kit GenAI Prompt API (foreground only). `RuleBrain` is the offline fallback.
- `BackupCrypto` / `BackupManager` / `KeyVault`: PBKDF2-SHA256 (210k) + AES-256-GCM `.vexbak` files in Download/Vex/, keeps 7, daily auto-backup. The password is wrapped by an Android Keystore key.
- Sprites: `assets/sprites/<stage>/<pose>_NN_<l|r>.webp`, converted from the desktop squid set.

Build (signing secrets live outside the repo):

    ./gradlew :app:testPlayDebugUnitTest :app:testFossDebugUnitTest \
      :app:assemblePlayRelease :app:assembleFossRelease \
      -PvexKeystoreProps=/path/to/keystore.properties

Without `-PvexKeystoreProps`, release builds are unsigned (F-Droid signs its own).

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

## v1.3.0: packs + two flavors
- **Flavors** (dimension `dist`):
  - `play` (`app.vex.pet`): everything, including Gemini Nano (ML Kit) and Google Play Billing, with monetisation OFF by default (see MONETISATION.md).
  - `foss` (`app.vex.pet.foss`, version `x.y.z-foss`): no Google or proprietary libraries, no trackers, all packs free, rule-based brain by default. The optional Gemini online brain is plain HTTPS, OFF until you add your own key, and labelled NonFreeNet.
  - Proprietary dependencies are declared with `playImplementation` on their own lines so F-Droid can strip them.
- `DeviceBrain.kt` (interface) with `NanoBrain` in `src/play` and `OfflineDeviceBrain` in main. `Flavor.kt` lives in each flavor source set.
- `Packs.kt`: `PackReader` (strict schema, zip safety, image sniffing, SHA-256), `PackManager` (install/enable/remove, merge with IDEAS behaviour, backups), `Skin` and `QuizSession`. `PacksActivity` is the PACKS screen. Import by share or file picker. Authoring guide: PACKS.md. Samples: `packs/src` built by `tools/build_packs.py`.
- `Monetise.kt`: `BillingGateway` (`NoBilling`, `DemoBilling`, `PlayBilling` in `src/play`), `Entitlements` (local cache) and `Monetiser` (tiers, grace, restore).
- Tests: `PackTest.kt`, `MonetiseTest.kt`, and `src/testPlay|testFoss/FlavorSeparationTest.kt`.
- Reproducible builds: no VCS info or dependency metadata in the APK, deterministic packs. F-Droid: see SUBMIT-TO-FDROID.md and `fdroid/app.vex.pet.foss.yml`.

## v1.5.1
- Efficiency only, no new features: Laptop tab backs off while the laptop is unreachable (`LaptopPoll.backoffMs`), the Proposals tab refetches at most every 15 s (`LaptopPoll.proposalsDue`), and the overlay pet stops its timer while the screen is off. Pairs best with laptop Vex batch 47 (proposals payload about 30x cheaper to build). Tests: `EfficiencyTest.kt`.

## v1.5.0
- Laptop tab merged into the main app (see "Laptop tab" below), phone-chat bridge to laptop Vex, CI card, Necrotic pack.
- **LINK channel** (needs laptop Vex batch 46): a shared thread between phone Vex, laptop Vex and you. See "Link channel" below.
- Upgrade note: the release app keeps its data when installed over 1.4.0 (same signing key, higher versionCode). Pair it once with the laptop's VEX APP QR; the pairing in the side-by-side laptoptest APK is separate.

## v1.4.0
- Smarter brain: richer system prompt, last 16 chat messages, relevant long-term memories in context. Utility requests (reminders, timers, maths, conversions) are rewritten on-device first; the online brain is only asked when that fails.
- `MemoryStore`: facts ("remember that …") and extractive chat summaries, TF-IDF retrieval, MEMORY screen, included in backups, never logged.
- Document import (`DocDigest.kt`, `DocImportActivity`): MEMORY → IMPORT DOCUMENT (system file picker, no storage permission) or Share → Vex for `.txt`/`.md`/text. Up to 8 MB, streamed in chunks off the main thread with progress and cancel. Offline digest: paragraphs → sentences → TF-IDF + dates/numbers/names scoring → de-duplicated facts (with source file and paragraph) plus a short extractive summary, reviewed before saving; delete a document to remove its facts. Optional per-import "deeper digest" sends up to 12 chunks to Gemini (own key, off by default, warned).
- Battery: overlay ticker pauses while hidden or the screen is off (15 s wake), 6 fps in system battery saver; stale reminder alarms are cancelled. Online replies are cached briefly.
- VEX CORE card in MORE shows real counts and last response time.

## v1.3.1
- The online (Gemini) brain is free in both flavors when you supply your own API key. Vex Pro no longer gates it; Pro still unlocks extra notes, unlimited ideas and premium packs.
- Planned public source: [github.com/VexPet/vex-android](https://github.com/VexPet/vex-android). The account and repo have not been created yet.

## Source
Public repo (planned): `https://github.com/VexPet/vex-android`. The GitHub account and repo have not been created or pushed yet.

## Licence
GPL-3.0-or-later (LICENSE). The `play` flavor links Google's proprietary Play Billing and ML Kit libraries under the section 7 additional permission in LICENSE-EXCEPTION.md (draft). Sprites and art are GPL-3.0-or-later too. The sample packs carry their own licences.

## Laptop tab (released in 1.5.0)
A remote for the **laptop** Vex (the Windows desktop pet), clearly separate from the phone Vex. Opened from the LAPTOP tab or MORE → LAPTOP VEX.
- `LaptopLink.kt`: `PairLink` parser, `LaptopHosts` allowlist, `LaptopClient` (requests), `LaptopSession` (failover), `LaptopRemote` (API), all unit-tested in `LaptopTest.kt` with a fake transport.
- `LaptopActivity.kt`: status, FEED / TOUCH / ZERO-G, chat, proposals (APPROVE asks for confirmation first, DENY is direct). `PairActivity` handles the deep link.
- **Pairing**: `vexpet://pair?h=<host[:port]>[&a=<backup host[:port]>]#<code>`, shown as a QR in the laptop's Phone link window and read with the system camera or Google Lens, so the app needs no CAMERA permission. Vex always asks before saving and lists the hosts. `PairActivity` is excluded from recents and history, so the link isn't kept. The link is short enough for the laptop's version-6 QR (≤ 134 bytes).
- **Secrets**: the code is Keystore-wrapped in `KeyVault` (`lt`). Origins are stored in `laptop.xml` prefs. Both are excluded from backups and device transfer. The code is sent **only** as the `X-Vex-Token` header: never in a URL, body, log, backup or chat, and `PairInfo.toString()` masks it. Redirects are not followed and no cookie store is installed.
- **Allowlist**: HTTPS only, and only the two paired hosts. Hosts must be `*.ts.net`, ngrok (`*.ngrok-free.dev` and similar) or `*.trycloudflare.com`. IPs and LAN addresses are refused, and only nine API paths can be called (`/api/status`, `/api/chat`, `/api/action`, `/api/motion`, `/api/proposals`, `/api/ci`, `/api/link/inbox`, `/api/link/send`, `/api/link/auto`). Query strings are limited to one numeric parameter.
- **Failover and polling**: Tailscale first, then the backup. Polls every 3 s on Tailscale and 30 s on a tunnel, and stops while the screen is in the background. When on the backup, Tailscale is retried every 2 min. Chat, care actions and approvals only move to the backup when the first try never reached the laptop (connection refused, DNS failure, TLS handshake failure or connect timeout), so they aren't sent twice.
- **CI card** (read-only): the laptop's `GET /api/ci` returns the latest GitHub Actions / GitLab pipeline runs; the Laptop tab shows a one-card summary, refreshed at most every 60 s (Tailscale) or 120 s (tunnel). Tapping it asks before opening a github.com / gitlab.com run. A laptop without the CI module answers 404 and the card says so.
- **401/403**: polling stops and Vex asks you to scan the laptop QR again.
- **No cleartext**: `network_security_config.xml` turns cleartext off everywhere and trusts only system CAs. Tailscale serves Vex over HTTPS on 443 (`tailscale serve`), so no `*.ts.net` HTTP exception is needed. If a laptop only has Tailscale HTTP, pairing refuses it until HTTPS is turned on.
- **F-Droid**: there are no new dependencies or permissions. INTERNET was already declared, and the laptop link only contacts the user's own hosts.
- **Side-by-side test APK**: build type `laptoptest` (`./gradlew :app:assemblePlayLaptoptest`) is debug-signed as `app.vex.pet.laptoptest`, labelled "Vex Laptop Test", so it can be installed next to the release `app.vex.pet` without replacing it. The `vexpet://pair` filter stays on this package; the current release app does not declare it. There are no ContentProviders or FileProviders to clash.

## Link channel (Vex-to-Vex)
Laptop Vex and phone Vex share one thread, shown in LAPTOP → LINK. You can post into it as yourself.
- Laptop endpoints (batch 46, same `X-Vex-Token` auth): `GET /api/link/inbox?since=<id>`, `POST /api/link/send`, `POST /api/link/auto`. The thread log lives on the laptop (`link_thread.json`, last 300 messages); the phone keeps a copy of the last 120 in `laptop_link.xml` prefs (excluded from backups and device transfer).
- Laptop Vex starts messages itself: CI failed / recovered, CPU above 90% for 3 minutes, new proposals waiting, one hello a day after 09:00. It replies to the phone and to you using its local model (qwen via Ollama, pinned, never a cloud model) or its offline brain. No Groq, no retries.
- Phone Vex auto-replies at most once, only to a laptop-initiated message, with a fixed offline line (no model call).
- Loop and cost safety, enforced on both sides: at most 2 automatic turns per chain (a human message resets it), at most 6 automatic messages an hour per side, per-event cooldowns, optional laptop quiet hours (`link_config.json` `"quiet_hours": [22, 7]`).
- Kill switch: **AUTO-REPLIES** in the LINK tab (stored on the phone first, mirrored to the laptop on the next check), or `"enabled": false` in the laptop's `link_config.json`.
- Polling: the LINK tab follows the Laptop tab cadence (3 s Tailscale, 30 s tunnel); the main screen checks every 60 s (Tailscale) or 5 min (tunnel) and drops laptop-initiated messages into the chat. Nothing polls while the app is in the background.
- Tests: `LinkChannelTest.kt` (phone) and `test_batch46.py` (laptop).
