# Vex monetisation (Play build only)

**Status: OFF.** No product exists, nothing can be charged, and no Play Console has been set up. In the default build (`BILLING_MODE=off`), Vex never contacts Google Play Billing and every feature and pack is unlocked.
The F-Droid (`foss`) build contains no billing code at all. It has every pack free and a "Support Vex" tip link instead (URL still to be decided).

## Products (placeholder IDs; create exactly these in the Console, or change `Products` in `Monetise.kt`)
| Product ID | Type | Suggested price (AUD, GST incl.) | Unlocks |
|---|---|---|---|
| `vex_pro_monthly` | Auto-renewing subscription, 1 month | A$3.99 (range A$3–5) | Vex Pro |
| `vex_pro_yearly` | Auto-renewing subscription, 1 year (optional) | A$29.99 | Vex Pro |
| `pack_<name>` e.g. `pack_neon_reef` | One-time in-app product (non-consumable) | A$1.49–2.99 per premium pack | That pack |

**Vex Pro** gives the online (Gemini) brain, extra memory (1000 notes instead of 200), unlimited self-edit ideas (instead of 5 a day) and all premium packs.
Free users keep everything else: the pet, the rule-based brain, Gemini Nano on the phone, the utilities, backups and all free packs.

A pack becomes paid when its manifest has `"premium": true, "productId": "pack_…"`. None of the three sample packs are premium.

## How it works in the app
- **Modes** are set at build time: `./gradlew assemblePlayRelease -PvexBilling=off|demo|live`. The default is `off`.
  - `off` means not on sale, so everything is unlocked.
  - `demo` uses a pretend store kept on the phone and clearly labelled DEMO. It never charges and is only for trying the screens.
  - `live` uses real Google Play Billing (Billing Library 9.1.0).
- **Entitlements are cached** in `files/entitlements.json`.
  - If Play is unreachable (offline, no Play Store, error), Vex keeps your saved purchases and says so.
  - Pro stays on for 35 days without a fresh confirmation from Play, then pauses until Play confirms again.
  - Pending purchases unlock nothing until they complete. Purchases are acknowledged.
- **Restore purchases**: MORE → VEX PRO → RESTORE PURCHASES asks Play for everything this Google account owns.
- **Downgrade is gentle.** If Pro lapses, nothing is deleted. Notes over 200 stay, and new notes just stop growing the list. A locked premium pack stays installed but switches off.
- **Tests** (`MonetiseTest.kt`) use a fake billing client. They cover off/none modes, free-tier locks, buying Pro and a pack, restore and refunds, billing unavailable, grace expiry, pending purchases, the demo store, the online-brain gate, the notes cap and the idea cap.

## Things to know (design caveats)
- **No server-side receipt check.** Verification happens on the phone, which is fine for a small app but can be bypassed on rooted phones. Add a server with the Play Developer API later if it matters.
- **Pack files can be copied.** "Premium" is a way to support the developer, not DRM.
- **The online brain uses your own Gemini key.** Charging Pro for something that runs on the user's own key may feel odd to users. You could keep it free and gate only memory, ideas and packs: change `Monetiser.allows(Feature.ONLINE_BRAIN)` to `true`. *Left for the maintainer to decide.*
- **Google's cut:** 15% on the first US$1M a year (subscriptions are always 15%). Prices in AUD include GST, and Google remits the GST for Australian buyers.

## What the maintainer must do (in order)
1. **D-U-N-S number** for the organisation (free, from Dun & Bradstreet). Google uses it to verify organisation accounts. It can take up to around 30 days.
2. **Create a Google Play Console *organisation* developer account** (US$25 one-off) with the ABN, D-U-N-S, legal name, address, website and a contact email and phone. Complete identity verification.
3. **Payments profile** (organisation, AU bank account) and **tax info**.
   - Merchant settings let you sell paid items.
4. **Decide the package name.** `app.vex.pet` can **never change** after the first upload. Choose the brand domain first if you want, for example `com.<yourdomain>.vex`.
5. Create the app in the Console.
   - Upload a release **AAB** signed with the upload key: `./gradlew :app:bundlePlayRelease` (Play App Signing).
   - Complete the store listing, content rating, privacy policy URL, data-safety form and target audience.
6. **Create the products** with the IDs above, or change `Products` to match.
   - Subscriptions: `vex_pro_monthly` with a base plan of 1 month, A$3.99.
   - One-time products: `pack_*`.
7. **Licence testers**: add tester Gmail addresses under Settings → License testing. Testers can buy without being charged.
8. **Closed test.** New *personal* accounts must run a closed test with **at least 12 testers opted in for 14 continuous days** before production. Organisation accounts are currently exempt, but running one is still a good idea.
   - Build with `-PvexBilling=live`, upload to the closed track and test buy, restore and cancel.
9. Apply for production. After approval, ship builds with `-PvexBilling=live`.
10. Set the F-Droid tip link (Liberapay or Ko-fi) in `app/src/foss/java/app/vex/pet/Flavor.kt` → `SUPPORT_URL`.

Nothing above has been done. No accounts, products, keys or charges were created.
