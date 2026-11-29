# Submitting Vex to F-Droid (checklist for the maintainer)

Nothing here has been done yet. No repository was created or pushed.

## 0. Decisions first
- **Licence:** GPL-3.0-or-later for code and art. The play flavor needs the section 7 exception in LICENSE-EXCEPTION.md. Confirm both.
- **Public source host:** GitHub, under a **new faceless brand handle** (not a personal handle; handle still to be chosen — placeholder `<BRAND_HANDLE>` below). F-Droid builds only from a **public** repo. Do not create, push or tag anything until the account and repo exist.
- **App ID:** `app.vex.pet.foss`.
  - F-Droid signs with its own key, and Android refuses to update an app signed by a different key.
  - A separate ID lets the F-Droid build sit next to the Play/sideloaded `app.vex.pet` instead of conflicting with it. Data does not move between them; use a backup to move it.

## 1. Make the public repo (you)
1. Create an empty public repo, e.g. `https://github.com/<BRAND_HANDLE>/vex-android`.
2. Check that nothing secret is in history. The keystore and `keystore.properties` live outside the project in `/workspace/vex-android-keys`, and `local.properties` is gitignored. Running `git log -p | grep -iE "storePassword|keyPassword|AIza"` (checked 29 Nov 2026) shows only the Gradle property lookups and the fake test key `AIzaTESTKEY…` in GeminiTest.
3. Push and tag:
   ```
   git remote add origin https://github.com/<BRAND_HANDLE>/vex-android.git
   git push -u origin main
   git tag -a v1.3.1 -m "Vex 1.3.1" && git push origin v1.3.1
   ```

## 2. Check it builds the way F-Droid will
```
git clone https://github.com/<BRAND_HANDLE>/vex-android /tmp/vx && cd /tmp/vx/app
sed -i -e '/playImplementation/d' build.gradle.kts      # same as the recipe's prebuild
cd .. && ./gradlew :app:assembleFossRelease               # unsigned APK
```
This was simulated here, and the unsigned APK's contents matched the signed one file-for-file.

Why the `sed`: F-Droid's scanner reads the whole Gradle file, and the ML Kit / Play Billing lines would be flagged even though only the `play` flavor uses them.

## 3. Open the merge request
1. Make a GitLab account (a brand handle is fine) and fork https://gitlab.com/fdroid/fdroiddata.
2. Copy `fdroid/app.vex.pet.foss.yml` to `metadata/app.vex.pet.foss.yml` and fill in `<BRAND_HANDLE>` and optionally Liberapay.
3. Optionally test locally: `fdroid readmeta`, `fdroid lint app.vex.pet.foss` and `fdroid build -v -l app.vex.pet.foss` (needs fdroidserver).
4. Commit with the message "New app: Vex", push and open a merge request. Follow the MR template, and say clearly that:
   - the `foss` flavor has no Google libraries
   - the online brain is NonFreeNet, off by default and needs the user's own key
   - Frankfurter (currency rates) is an open-source service
5. Answer reviewer questions. Review usually takes days to weeks.

## 4. Store listing
F-Droid reads `fastlane/metadata/android/en-US/` from the repo: title, short and full description, `changelogs/<versionCode>.txt`, icon and phone screenshots. Add a new `changelogs/N.txt` with each release.

## 5. Reproducible builds (optional, later)
The build is set up for it:
- no VCS info
- no dependency metadata block
- deterministic sample packs
- pinned Gradle wrapper
To have F-Droid ship *your* signature, publish signed APKs as release assets, then add `Binaries:` and `AllowedAPKSigningKeys: 5cc8e2a1da8fa02c9c22897c93e2e1b32342dce33f435337552333606755f722` to the metadata. Otherwise F-Droid signs with its own key, which is the default and is fine.

## 6. Each new release
Bump `versionCode` and `versionName`, add `changelogs/<code>.txt`, then tag `vX.Y.Z`. `UpdateCheckMode: Tags` finds it automatically.
