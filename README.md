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
