# App Store screenshots

**Status:** Plan locked 2026-11-28. Real-screen exports built 2026-12-13 in `design/app-store/export/`; not yet uploaded.

**Live mock:** [Evenly App Store Screenshots canvas](https://claude.ai/artifact/M279hDLkpdJ93SG4zm4bGv) (Claude Design, private to the owner).
**Snapshot of the approved mock:** [`design/app-store/screenshot-strip-v1.dc.html`](../../design/app-store/screenshot-strip-v1.dc.html).

## Why this direction

Store listings that show a caption above a shrunken full-screen screenshot convert poorly. The model
we are copying (a reference listing at ~7x the installs of its plain twin) does four things:

1. **The headline is the hero.** One or two words per frame, huge, mixed weight: a sans lead line plus
   an italic serif punch word. It must read at search-result thumbnail size.
2. **Crop to the moment.** Phones are tilted, cropped off the bottom, pushed to edges. The one UI
   element that matters is pulled out of the phone as an enlarged floating card.
3. **One continuous strip.** Cards and objects bleed across frame edges so swiping reads as one story.
4. **Color rhythm.** Loud solid frames alternate with light ones, opening on the loudest.

Floating cards must **not cover readable phone content** (owner feedback 2026-11-27): place them over
empty screen area or in the gaps between phones.

## The strip (6 frames, left to right)

| # | Ground | Lead / *punch* | Content |
|---|---|---|---|
| 1 | Blue `#3762E3` | Split any expense, / *evenly* | Tilted Home: trip group + one-time splits side by side. "5 friends, one trip" avatar card bleeds into 2. |
| 2 | Soft blue `#EFF4FF` | Made for / *group trips* | Puerto Rico trip group (Airbnb, Uber, ferry...). Enlarged "Airbnb, Condado $1,250.00, split 5 ways, $250.00 each" card. |
| 3 | Surface `#F6F8FB` | Or just / *one dinner* | One-time split: Pizza night $92.40 split evenly 4 ways. "No group needed" pill; "$23.10 each" card bleeds into 4. |
| 4 | Blue | Upload the / *receipt* | Paper receipt (Marisol) behind a phone showing the parsed items, "5 items read · matches total". Item cards lift off toward 5. |
| 5 | Soft blue | Everyone / *picks* / what they ate | Claim list with avatars, "Tap to pick" on open items, "Maya's share $38.85" card. |
| 6 | Blue | Friends don't need / *the app* | Maya's text with the link, Diego picking in the browser at split-evenly.app, "Just a link. No download." pill. |

Story beats chosen by the owner: works for one-time expenses **and** group trips; scan receipt and pick
items; friends need no app. "Free, no paywall" and "settle in your own app" were deliberately left out
of the frame list.

## Demo data (must stay consistent across frames)

- **Marisol receipt:** Mofongo 18.00, Pastelón 16.50, Piña colada 12.00, Tostones 9.50, Mahi-mahi 24.00.
  Subtotal 80.00, tax 11.5% 9.20, tip 18% 14.40, **total 103.60**. Tax and tip are shared in proportion
  to what each person ordered (multiplier 1.295).
- Maya: Mofongo + Piña colada = $30.00, so **$38.85**. Jo: Pastelón. Diego: Tostones + Mahi-mahi = $33.50, so **$43.38**.
- **Pizza night:** $92.40 split evenly between You, Maya, Diego and Ana, **$23.10 each**, so you're owed $69.30.
- **Puerto Rico trip:** 5 people, Nov 12 to 17; you're owed $84.50. Home total owed: $153.80.

## Visual spec

- Canvas: each frame is 440×956 CSS px, exported at 3x = **1320×2868** (iPhone 6.9" App Store size).
- Type: IBM Plex Sans 600 for leads (36px), Instrument Serif italic for punch words (84px), IBM Plex
  Mono for every amount. White text on blue frames; punch word in `#3762E3` on light frames.
- Phones: dark bezel, no fake status bar, 4–7° tilts, cropped at the bottom edge.

## How the exports are made

- **Demo data:** prod test account `storeshots@sharecost.test` (same test password as the
  claude test account). Launch signed in with
  `xcrun simctl launch <udid> app.splitevenly -debugEmail storeshots@sharecost.test -debugPassword test1234`.
  Status bar: `simctl status_bar override` with 9:41, 100% discharging, full bars.
- **Captures:** raw `simctl io screenshot` PNGs (1206×2622) in `design/app-store/captures/`. Frame 6 is the real
  web claim page in sim Safari; paste the link into the address bar, since `simctl openurl` hands it to the app.
- **Composition:** `design/app-store/build/strip.html` is the approved strip with real captures in the phones and
  floating cards cropped from them (`data-x/y/w/h` are source-pixel crops). The paper receipt and the chat bubble
  are the only drawn elements. Web captures there have Safari's back-to-app link painted out.
- **Export:** render the strip at 3× with headless Chrome (`--force-device-scale-factor=3 --window-size=2640,956`),
  slice into six 1320×2868 RGB PNGs (no alpha; App Store Connect rejects it).

## Next steps

1. Upload the six PNGs to App Store Connect (6.9" iPhone slot).
2. Decide on Google Play sizes.
3. Soft-delete the demo data when the listing no longer needs it.
