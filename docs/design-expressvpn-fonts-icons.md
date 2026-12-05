# ExpressVPN fonts & icons — research findings for V2PLUS

Researched 2026-12-05 from expressvpn.com itself (homepage resource
loads, the official brand-guidelines page) and the foundry that makes
its display typeface. This document records **what ExpressVPN actually
uses, what it costs legally, and what V2PLUS should use instead**.
Nothing proprietary is downloaded, bundled, or redistributed: no
FS Kim font files, no ExpressVPN icon/logo artwork. Adapt the measured
metrics; keep V2PLUS identity (shield-check launcher mark, Lucide UI
icons, English UI).

Companion: `docs/design-expressvpn.md` (layout/colour spec v2).

---

## 1. Webfonts on expressvpn.com (verified from live resource loads)

Two families do all the work on the site, plus a legacy fallback:

| Family | Role on expressvpn.com | Weights actually loaded | Fallback stack | Source / delivery |
| --- | --- | --- | --- | --- |
| **FS Kim Text** | Headlines, display, the serif wordmark voice — hero headings, section headings, editorial leads | 500 (Medium) confirmed loaded (`fs-kim-text-medium.woff2`, ≈47 KB, self-hosted under `/wp-ws/themes/expressvpn/assets/fonts/`); family used at 500 and 700 across pages | `serif` | Fontsmith (Monotype) — **proprietary, paid licence** |
| **Inter** | All UI text: body, navigation, buttons, labels, card headings, captions | 400, 500, 600, 700 | `system-ui, sans-serif` | Google Fonts (`fonts.googleapis.com/css2`, Inter variable/subset files from `fonts.gstatic.com`) — **SIL Open Font License 1.1, free** |
| Arial | Legacy/utility components and system prompts only | 400, 700 | `sans-serif` | System font, not a webfont |

Measured type behaviour on the site (third-party style crawls of the
live CSS agree with each other):

- **Type scale:** Perfect Fourth (1.333) from a 14px base on one crawl,
  Minor Third (1.2) from 16px on another — the site mixes marketing and
  app-guide templates, so treat the scale as: display 64 / heading-lg
  32 / heading 24–20 / body-lg 16 / body 14, line-heights 1.0–1.25 for
  FS Kim headings, 1.72–1.83 for Inter body.
- **FS Kim headings:** weight 500, line-height 1.0 at 64px,
  letter-spacing **−0.016em** at large sizes (0 at ≤18px). Broad
  proportions, short wedge serifs, softened corners (foundry
  description).
- **Inter UI text:** 400 body, 500 emphasised body/nav, 600 subheads
  and strong emphasis, 700 headings/active states. Uppercase micro
  labels exist (10–12px, 600–700, tracking **0.133–0.14em**) — the
  site's eyebrow/assurance labels.
- **Primary CTA:** Inter, white on Forest Teal / Mint `#0F866C`,
  radius 34px (full pill), padding 14px × 24px. Ghost button: 1px
  Midnight `#001D2F` border, radius 10px.

**The app is not the website.** The ExpressVPN mobile app UI uses the
system sans (Roboto on Android) — see `design-expressvpn.md` §v2.4:
titles 16–17sp semibold (600), no 700 screen titles. FS Kim appears
**only** in marketing/brand surfaces, never in the app UI. V2PLUS
therefore does not need a serif anywhere in the product UI.

### Licensing status — fonts

| Font | Licence | May V2PLUS bundle it? |
| --- | --- | --- |
| FS Kim / FS Kim Text (Fontsmith, a Monotype brand; FS® is a registered Fontsmith trademark) | Commercial. Sold per-style on MyFonts (from ≈US$80/style; webfont and app-embedding licences are separate paid tiers) | **No** — not without buying an app-embedding licence. Do **not** download the `.woff2` files from expressvpn.com: ExpressVPN's licence covers ExpressVPN only. |
| Inter (Rasmus Andersson) | SIL Open Font License 1.1 | **Yes** — free for app embedding, incl. commercial use; keep the OFL notice. |
| Roboto (Google) | Apache License 2.0 | **Yes** — and it is already the Android system sans. |
| Lora (Cyreal) — closest free serif *feel* to FS Kim (sturdy, wedge-ish serifs, editorial) | SIL Open Font License 1.1 | Yes, if a serif is ever wanted for marketing-style surfaces (not needed in the app UI). |

**Decision for V2PLUS (implementation-ready):**

- UI text = **Roboto** (system `sans-serif` / `sans-serif-medium`,
  which is what `themes.xml` already resolves) **or bundled Inter**
  400/500/600/700 if pixel-parity with the ExpressVPN *website* feel
  is wanted on non-Android surfaces. In-app, Roboto 400/500/600 maps
  1:1 onto Inter's working weights; do not synthesise 700 for titles —
  ExpressVPN caps screen titles at semibold (600).
- Tabular figures for timer/ping (`fontFeatureSettings="tnum"` /
  `android:fontFeatureSettings`), matching the site/app behaviour.
- Uppercase micro labels (section eyebrows, if used): 10–12sp,
  weight 600, letter-spacing 0.13em — the one distinctive Inter
  behaviour worth copying.
- FS Kim: **do not bundle, do not download.** If the owner ever wants
  the serif headline voice (e.g. an About/marketing screen), use
  **Lora 500** (OFL) at −0.016em tracking, or buy an FS Kim app
  licence from Monotype/MyFonts first.

## 2. Icon style on expressvpn.com and in the app

There is **no public ExpressVPN icon font or downloadable UI icon
set**. Two distinct icon languages exist, and they must not be
confused:

### 2.1 Website marketing icons — bespoke illustration, do not copy

The homepage feature list ("Servers in 113 countries",
"Best-in-class encryption", "24-hour live chat support",
"TrustedServer technology", "Lightning-fast speeds", "No activity
logs"…) uses **custom illustrated PNG artwork** (rounded,
filled/duotone spot illustrations), drawn for ExpressVPN. They are
brand assets, not a stroke icon system, and are not licensed for
reuse. V2PLUS must not ship them.

### 2.2 App / UI icons — outline system (measured from shipped-app screenshots)

| Property | Measured value |
| --- | --- |
| Grid | 24dp |
| Stroke | ≈1.8–2dp, uniform |
| Caps / joins | Round / round |
| Fill | None (outline only); selected bottom-nav item goes filled or heavier-weight |
| Colour | Midnight/green-grey ink `#12211A` family, or Mint `#0F866C` for active/functional accents; never blue |
| Sizes | 22dp toolbar/nav, 16dp inline/section, ≈36dp power glyph inside the 82dp disc |

Core glyph set the design needs, and the geometry notes that matter:

| Glyph | Geometry notes (from official screenshots) |
| --- | --- |
| Power | Vertical stem from top-centre to centre + open arc broken at the top (≈300° arc); glyph ≈44% of the white disc diameter |
| Location pin | Teardrop, point at bottom-centre, circular hole centred slightly above middle; sits after "Change" on the Selected Location card |
| Shield / lock | Status semantics are carried by a small **lock** on the desktop/banner "Protected" wording; the mobile home status line itself has **no** lock icon (spec v2.3). Shield forms appear in security/add-on rows |
| Globe | Circle + equator + one meridian ellipse (locations/assistant rows) |
| Speed / gauge | Speed Test uses a gauge/speedometer arc with needle; section "Fastest" uses a **bolt (zap)** |
| Check | Single-stroke check, round caps, used in quality/confirmation states |
| Chevrons | Single-stroke `<` / `>` / `⌄`, ~2dp, round caps — back (header), expand (country groups), forward (card rows) |
| Clock / history | Recent Locations section header |
| Thumbs-up | Most Popular section header |
| Circled `?` | Locations header end icon, Help nav item |
| Signal bars | 4 ascending bars (heights ≈4/7/10/13dp) beside the quality label, Mint when "Excellent" |

### Licensing status — icons, and the V2PLUS equivalent

ExpressVPN's UI glyphs are its own proprietary artwork; there is no
licence under which V2PLUS may copy the vector paths. The freely
licensed equivalent that matches the measured metrics almost exactly
is **Lucide** (ISC License, lucide.dev) — 24dp grid, **2dp stroke,
round caps and joins, outline-only** — which is already the V2PLUS
icon system (71 Lucide-derived drawables in
`app/src/main/res/drawable/`, each file header cites "Lucide …
v1.88.0 (ISC)"). Keep it. Mapping for the required set (all already
present in the repo):

`power` → `ic_power.xml`, `map-pin` → `ic_map_pin.xml`,
`shield-check` → launcher/notification mark, `globe` → `ic_globe.xml`,
`gauge` + `zap` (Fastest) → `ic_ping.xml` / `ic_zap.xml`,
`check` → `ic_check.xml`, `chevron-left/right/down` →
`ic_chevron_left.xml` / `ic_chevron_right.xml`, `history` →
`ic_history.xml`, `thumbs-up` → `ic_thumbs_up.xml`,
`help-circle` → `ic_help_circle.xml`, signal bars → locations
signal drawables. One consistency fix: keep every drawable on the
22dp-rendered / 24dp-viewport Lucide geometry (a few older files,
e.g. `ic_globe.xml`, are 18dp — normalise at implementation time).

## 3. Logo and brand-mark usage rules (official brand page)

From <https://www.expressvpn.com/affiliates/brand> (the affiliate
brand-guidelines page — the only public usage rules ExpressVPN
publishes):

- **The mark:** a stylised lowercase "e" built from thick rounded
  strokes with a horizontal band of negative space through its centre
  (the "forward-motion"/speed mark), paired with the **FS Kim serif
  wordmark** "ExpressVPN".
- **Colour:** the logo is used **only in ExpressVPN Red `#DA3940` or
  white**, in the colour pairings given in the asset download. Never
  recolour it (not Mint, not Midnight, not green).
- **Clear space:** the logo must be surrounded by clear space on all
  sides; the amount is **determined by the width and height of the
  icon** (the exclusion zone scales with the mark itself — no fixed
  pixel value is published in text).
- **Sizing:** a sizing guide is published (as a diagram in the asset
  set) "to ensure legibility and consistency at different sizes";
  exact minimum sizes are given in the downloaded asset guide, not
  in public page text — do not invent numbers.
- **Misuse:** "The logo must always be used in accordance with the
  guidelines" — the published misuse diagrams cover the standard
  prohibitions (no recolouring, distortion, rearrangement, effects,
  or off-palette backgrounds). Assets are distributed as a controlled
  download for affiliates/press.
- **Palette discipline:** "We never use them all at once… we dial up
  certain colors" — one accent family per surface (for the app:
  Mint + hero greens), exactly the rule the V2PLUS palette follows.

**Consequence for V2PLUS:** the ExpressVPN logo, "e" mark, and
wordmark are trademarks and are **not** used anywhere in V2PLUS — not
in the UI, not in the launcher icon, not in store copy. The V2PLUS
shield-check launcher mark stays. The transferable rules are the
*discipline* only: one mark, fixed colours, clear space proportional
to the mark, never recolour/distort it.

## 4. Implementation checklist (for the design/integration agents)

1. Typography: Roboto/system sans 400/500/600 in-app (600 cap for
   titles), `tnum` for timer/ping, optional 10–12sp/600/+0.13em
   uppercase micro labels. No serif in product UI; no FS Kim files.
2. If website-parity text is ever needed outside the app, Inter
   400/500/600/700 (OFL 1.1, bundle the licence notice) is the exact
   family ExpressVPN itself uses for UI text.
3. Icons: Lucide only (ISC), 24dp grid, 2dp round stroke; normalise
   the remaining non-22dp drawables; Mint `#0F866C` for functional
   accents, ink `#12211A` family otherwise, no blue.
4. Never ship: FS Kim files, ExpressVPN marketing illustrations,
   ExpressVPN logo/"e" mark/wordmark, or the red `#DA3940` as a
   V2PLUS identity colour.

## Sources

- expressvpn.com homepage — live resource loads observed 2026-12-05:
  `fs-kim-text-medium.woff2` self-hosted from the ExpressVPN theme
  assets; Inter served from Google Fonts.
- ExpressVPN brand guidelines (official):
  <https://www.expressvpn.com/affiliates/brand> — palette, clear
  space, sizing, colour and misuse rules quoted in §3.
- ExpressVPN, "ExpressVPN's Brand Gets a Redesign" (2021 identity,
  DesignStudio): serif typeface chosen for "established trust and
  authority"; forward-motion icon.
  <https://www.expressvpn.com/news-pr/new-brand-design-journey>
- Fontsmith / MyFonts, FS Kim family page: display + text versions,
  wedge serifs, commercial pricing/licensing, FS® trademark.
  <https://www.myfonts.com/collections/fs-kim-font-fontsmith>
- Independent live-CSS crawls of expressvpn.com (The UI Index font
  index: "expressvpn.com — fsKim, Inter"; VisualModo/PANO style
  extractions) — weight, scale, tracking and fallback values in §1.
- Inter licence: SIL Open Font License 1.1 (rsms/inter). Roboto:
  Apache License 2.0. Lucide: ISC License (lucide.dev). Lora: SIL
  OFL 1.1.
