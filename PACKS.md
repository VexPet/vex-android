# Writing Vex packs

A pack adds **data only** to Vex: a skin, personalities, reply rules, catchphrases, shortcuts, quizzes, routines and online-brain prompt templates.
A pack can't contain code, can't ask for permissions and can't add links. Vex checks every pack with the same rules it uses for IDEAS and refuses anything else.

## File formats
- **`something.json`**: the manifest on its own. Use this for packs with no images.
- **`something.vexpack`**: a zip with `manifest.json` at the root, plus optional `images/*.png|webp`, `README.md` and `LICENSE`. Anything else is refused, including other files, folders, `..` paths, code or web files, and archives that are too big.

Install a pack in either of these ways:
- **MORE → PACKS → + ADD PACK FILE**
- Share the file to **Vex** from any app (Files, Drive, a chat app). You can also share or paste JSON text containing `"format": "vex-pack"`.

Vex then shows the pack's contents and its SHA-256 before you confirm. Packs are **unsigned community files**, so compare the SHA-256 with the one the author published.

## Manifest
```json
{
  "format": "vex-pack", "formatVersion": 1,
  "id": "yourhandle.my-pack",          // a-z 0-9 with . _ -  (unique; installing the same id updates it)
  "name": "My Pack",                    // up to 40 chars
  "version": "1.0.0",                   // up to 3 numbers
  "author": "@yourhandle",              // a handle only: 2-32 chars of A-Z a-z 0-9 _ . -
  "licence": "CC-BY-4.0",               // an SPDX id (see below) or LicenseRef-something
  "description": "What it adds",        // up to 300 chars
  "permissions": [],                    // must be missing or empty
  "minAppVersion": 4,                   // optional: Vex versionCode needed (1.3.0 = 4, 1.3.1 = 5)
  "premium": false, "productId": null,  // see "Paid packs"
  "contents": { ... }
}
```
Unknown keys are refused, which catches typos and keeps packs data-only.

Allowed licences: CC0-1.0, CC-BY-4.0, CC-BY-SA-4.0, CC-BY-NC-4.0, CC-BY-NC-SA-4.0, MIT, Apache-2.0, BSD-2-Clause, BSD-3-Clause, GPL-3.0-only, GPL-3.0-or-later, LGPL-3.0-or-later, MPL-2.0, Unlicense, LicenseRef-*.
If you recolour Vex's own sprites, your pack must stay GPL-3.0-or-later, because the sprites are GPL.

## contents
All text follows the IDEAS rules: no links or web addresses, length limits, and no talk of keys, permissions or networks in personas.

| key | shape | limits |
|---|---|---|
| `skin` | `{"colors": {"primary","accent","dim","background"}, "font", "sprites": {pose: [image paths]}}` | `#RRGGBB` colours. Primary and accent need contrast ≥ 3:1 against the background. Fonts: mono, sans, serif, condensed, casual, cursive (system fonts only). Poses: hover, float, eat, pet, play, sleep, hungry, talk, with up to 12 frames each. Images are PNG/WebP, ≤ 512×512 px and ≤ 256 KB each, with up to 48 images per pack. Missing poses use the normal squid. |
| `personas` | `[{"name","persona","greeting"}]` | Up to 5 personas, using the IDEAS persona rules. Say **use persona NAME**. Vex proposes it, you approve it, and you can UNDO it. |
| `rules` | `[{"trigger","reply"}]` | IDEAS reply-rule limits. Your own IDEAS rules always win. |
| `catchphrases` | `["..."]` | IDEAS catchphrase limits. |
| `shortcuts` | `[{"phrase","commands":[...]}]` | Commands come from the safe list only: feed, pet, play, sleep, wake, zerog, land, stats, notes, time, help, note, torch, timer, battery, open app, todos, todo add, reminders, agenda, calc, convert, tip, gst, settings panel, quiz, routine and packs. **No** calls, texts, volume, cancel or prompts. |
| `quizzes` | `[{"title","questions":[{"q","choices":[2-4],"answer":index,"explain"}]}]` | Up to 5 quizzes and 50 questions each. Say **quiz** or **quiz TITLE**. Answer with a, b, c, d or 1–4, **skip**, or **stop quiz**. Each round asks up to 10 shuffled questions. |
| `routines` | `[{"title","todos":[...],"reminders":[{"at":"HH:MM","text"}]}]` | Up to 8 routines, each with up to 10 to-dos and 6 reminders. Say **routine TITLE**. This adds the to-dos and sets each reminder for its next HH:MM. |
| `prompts` | `[{"name","template"}]` | Up to 8 prompts. The template is ≤ 500 chars and must contain `{input}`. Say **prompt NAME: your text**. Prompts only run when the online brain is on. |

Totals across all enabled packs are capped at 60 rules, 40 catchphrases and 30 shortcuts. Up to 20 packs can be installed.

## Paid packs (Play build only, not on sale yet)
Set `"premium": true, "productId": "pack_my_pack"`. The productId must match `pack_[a-z0-9_]{2,36}` and an in-app product in the Play Console.
A premium pack installs but stays locked until the owner buys it or has Vex Pro.
In the free-software (F-Droid) build, and while sales are off, every pack is free.
A pack file is just data, so a paid pack can be copied. "Premium" is a way to support the developer, not copy protection.

## Building a .vexpack
Zip it with `manifest.json` at the root:
```
cd my-pack && zip -X -r ../my-pack.vexpack manifest.json images README.md LICENSE
sha256sum ../my-pack.vexpack     # publish this next to the download
```
The samples in `packs/src/` are built by `tools/build_packs.py` (deterministic zips, so stable hashes).

## Samples
- **Necrotic** (`vex-necrotic.vexpack`, GPL-3.0-or-later): a near-black and blood-red skin with recoloured sprites (blackened body, red veins and eyes), plus the Necrotic sentinel persona.
- **Neon Reef** (`vex-neon-reef.vexpack`, GPL-3.0-or-later): a cyan and coral skin with recoloured sprites, plus the Reef drifter persona.
- **Aussie Trivia** (`vex-aussie-trivia.json`, CC-BY-4.0): two 10-question quizzes and a Quizmaster persona.
- **Focus and Habits** (`vex-focus-habits.vexpack`, CC0-1.0): routines, "focus time" and "break time" shortcuts, prompt templates and a rule.
