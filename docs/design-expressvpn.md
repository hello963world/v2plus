# ExpressVPN-style design reference for V2PLUS

This document analyzes the reference image supplied by the project owner
(`d-expressvpn-review-hero.jpeg`, two phone screens) and public information
about the redesigned ExpressVPN mobile app, then maps the design language to
V2PLUS screens and components.

It is a design reference only. Do **not** copy the ExpressVPN logo, wordmark,
icons, map artwork, screenshots, or other brand assets into V2PLUS. Adapt the
layout grammar, color roles, spacing, and component patterns; keep V2PLUS
identity (shield-check mark, Lucide icons, English UI).

Sources consulted:

- The supplied reference image, examined visually and sampled pixel by pixel.
- ExpressVPN, "ExpressVPN's mobile app for Android and iOS gets a major
  update" (2025 redesign announcement):
  <https://www.Expressvpn.com/blog/expressvpn-mobile-app-upgrade/>
- Tom's Guide, "ExpressVPN has significantly redesigned its mobile apps":
  <https://www.tomsguide.com/computing/vpns/expressvpn-has-significantly-redesigned-its-mobile-apps-heres-whats-new>
- ExpressVPN affiliate brand guidelines (official brand palette):
  <https://www.expressvpn.com/affiliates/brand>

---

## Implementation status (v1.2.9)

The spec below is the research record. The shipped app follows it with
these deliberate, owner-approved deviations, which supersede the
corresponding spec rows:

- **Hero background:** one smooth radial gradient centred on the power
  disc (lime → mint → page background), instead of separate concentric
  bands. The disconnected state uses a desaturated grey gradient from
  the same family. Implemented in `bg_home_hero.xml` /
  `bg_home_hero_off.xml` via the `heroGradient*` theme attributes.
- **Flags:** rectangular at the natural 4:3 aspect (44×33dp in server
  rows and country headers, 40×30dp on the selected-location card,
  24×18dp on the map chip), slight rounding, hairline outline only.
- **Logs placement:** the log viewer is a developer tool. It is hidden
  from the bottom navigation, the drawer, and Settings unless
  Developer Mode is enabled (Settings → Advanced → Developer mode).
- **Settings:** grouped into eight sections (Connection, Routing,
  DNS, Privacy & Security, Appearance, Subscription, Advanced,
  About), each row with a Lucide icon, title, and summary.

---

# Spec v2 (2026-12-05) — measured from official references

v2 supersedes v1 wherever they conflict. It is based on references
downloaded to `~/workspace/expressvpn-refs/` (study only, never shipped;
index in that folder's README): the official ExpressVPN blog redesign
screenshots, the official iPad-redesign and server-page phone shots on
expressvpn.com, the official brand page, the Google Play listing, and
2025 Android/iOS screenshots of the shipped app. Findings:

- **GitHub:** `github.com/expressvpn` is the official org (14 public
  repos: Lightway protocol, wolfssl-rs, leak-testing, browser
  extension). It contains **no mobile-app UI code or design assets** —
  the app design is closed-source. The official design references are
  the brand page and the published app screenshots, not a repo.
- **Official brand palette (brand page, exact):** Red `#DA3940`,
  Midnight `#001D2F`, White `#FFFFFF`; secondary Sand `#F0EACF`,
  Neon `#D4E300`, Peach `#F4A377`, Sky `#B6D1D0`, Blue `#365996`,
  Berry `#7E0F53`, Mint `#0F866C`. There is **no official "Express
  green" UI hex** — the app hero greens are screenshot-sampled only
  (below), and the UI accent teal is Mint `#0F866C`.

## v2.1 Pixel anatomy (measured ratios, 390dp-wide phone)

Home (connected), top → bottom, fractions of screen height:

| Band | Fraction | Content |
| --- | --- | --- |
| Status bar | 0–0.06 | Dark text/icons on hero green |
| Hero arcs | 0–0.30 | Concentric arcs centred on the power disc centre; ~4 visible bands; lightest lime at centre, deeper green at corners/edges |
| Power disc | centre ≈ 0.30 | White disc Ø ≈ 21% of screen width (≈82dp); glyph ≈ 44% of disc (≈36dp), Mint teal |
| Status line | ≈ 0.36 | One centred line (see v2.3) |
| Selected Location card | ≈ 0.40–0.47 | White card, 16dp side margins |
| Smart/Recent mini cards | ≈ 0.48–0.54 | Two half-width white cards side by side |
| Map card | ≈ 0.55–0.71 | Pale Sky-tinted map, dot + VPN IP label |
| Stat cards | ≈ 0.72–0.84 | Time Protected (with Mon–Sun mini bars) + Protocol |
| Assistant row | ≈ 0.85–0.90 | White card row + chevron |
| Bottom nav | ≈ 0.93–1.0 | White, 5 items, hairline top |

Locations: header row ≈ 52dp (back chevron start, **centred** title
16–17sp semibold, circled-? icon end, all on cream, no shadow);
search ≈ 40dp, white, radius 12dp, 16dp margins; segmented ≈ 32dp,
track `#EFEFE4`-family pill, selected = white pill, label semibold
dark/Mint, unselected muted; section header row ≈ 15sp semibold +
16dp outline section icon, right action Mint 13sp + chevron-down;
server rows ≈ 48dp, flag ≈ 26×19dp radius 3dp, name 15sp, quality
label Mint 13–14sp + 4-bar signal (bars ascending 4/7/10/13dp);
recent/popular rows show a grey **ms value** right (not a quality
label) and a caption "1 location | < 100 servers" / "N locations"
under country names; expanded country city rows are indented to the
text column and carry flag-less name + ms; hairline dividers appear
between some list rows (inset to text column) — v1's "no dividers"
was wrong.

## v2.2 Exact colour corrections (v1 implementation tokens are wrong)

| Role | Correct (v2) | Shipped 1.2.7 | Error |
| --- | --- | --- | --- |
| UI accent / power glyph / quality / switches | Mint `#0F866C` | `#178A50` (invented green) | Wrong hue family |
| Page background | `#F8F8EE` (sampled dominant) | `#F4F3EC` | Slightly grey/dark |
| Hero bands (centre→edge) | `#D7E021`→`#A9CE15`→`#79B527`→`#3FAE1E` (sampled from shipped-app screenshots; centre is yellow-lime, not green) | base `#178A50` with pale `#DDF2D2` container arcs | Far too dark + one arc nearly white |
| Text primary | `#12211A` | `#14201A` | Negligible |
| Text secondary | `#6B7A70` | `#5F6F66` | Slightly dark |
| Segment track | `#EFEFE4` | outlined Material buttons (no track) | Wrong component |
| Dark theme | "Twilight" + Sand/Midnight/Sky/Neon theme family exists officially (Jun 2025); dark surfaces are Midnight-derived | `#0D1712` green-charcoal (invented) | Acceptable adaptation, not official |

## v2.3 Component states (observed)

- **Connected:** status text is "**Connected | HH:MM:SS**" on the
  home screen (timer tabular, same dark colour, separator " | ").
  "Protected" is the wording of the connected banner/notification
  and desktop app, not the mobile home status line. No lock icon on
  the mobile home status line.
- **Disconnected/idle:** hero arcs turn **grey** (`#A3ACB1` family,
  sampled from the official Speed Test screenshot) — the whole hero
  desaturates, not just the glyph; primary button shows a play/glyph
  state on Speed Test, power glyph muted on home; status reads
  "Not Protected" (desktop) / "Tap to connect" (mobile promo shots).
- **Connecting:** no official screenshot found; keep v1 derivation
  (pulsing arcs/glyph) — marked unverified.
- **Selected Location card:** two official variants exist — owner
  hero: "Change" text + pin icon at end; shipped-app screenshots:
  a plain chevron at end. Either is official; mixing both is not.
- **Switches** (Add-ons/Profile): iOS-style pill switches, on-state
  solid Mint/green, thumb white; section headers bold dark 15sp,
  description text grey 13sp directly under the header; rows live in
  white cards on cream with 12–16dp gaps — the same card grammar as
  home, app-wide.

## v2.4 Typography (v2)

ExpressVPN's brand typeface is a proprietary serif for headlines in
brand/marketing (2021 identity); the **app UI is sans** (system
sans: SF on iOS, Roboto on Android). App scale confirmed from
screenshots: title 16–17sp semibold, section 15sp semibold, row
15sp regular/medium, caption 11–12sp, status 15–16sp semibold,
bottom-nav label 10sp. No bold (700) screen titles — semibold (600)
throughout; v1's "bold" wording overstates several elements.

## v2.5 Deviation list — shipped 1.2.7 vs this spec

Severity: B = breaks the look, M = noticeable, m = minor.

| # | Deviation | Sev |
| --- | --- | --- |
| D1 | Accent is invented `#178A50` everywhere (power glyph tint, Change, switches, progress, selection) instead of official Mint `#0F866C` | B |
| D2 | Hero drawable is 3 theme-attr ovals on a `#178A50` base (one arc = pale `#DDF2D2` container) — too dark, wrong arc colours/order, arcs not centred on the power disc; `ev_hero_*` sampled tokens exist but the hero does not use them | B |
| D3 | Hero contains a white bold tagline "Fast, private, secure" — the reference hero is empty except one small outline icon at top-end | M |
| D4 | Power disc 92dp with 40dp glyph (spec ≈82/36dp) and **no shadow at all** (owner's earlier no-shadow rule; reference disc has a soft shadow — conflict to resolve with owner) | M |
| D5 | Status line reads "Protected \| timer" at 17sp bold, timer in variant colour; spec: "Connected \| HH:MM:SS", 15–16sp semibold, single colour | M |
| D6 | **Map card missing entirely** — a defining element of the redesign (selected server + VPN IP on pale map) | B |
| D7 | Smart Location / Recent Location mini-card row missing | M |
| D8 | "Session" card (timer + traffic) replaces "Time Protected" (weekly total + Mon–Sun bars); no bar chart | M |
| D9 | Secure Device Assistant row missing; instead a legacy connection-test bar sits on Home | M |
| D10 | Cards use hairline stroke + 0 elevation; reference cards have **no border** and a soft warm shadow; card radius 16dp vs 14dp | M |
| D11 | Selected-card flag is 44dp square (server-row component) vs ≈28×20dp rectangle; name 16sp bold vs 15sp semibold | M |
| D12 | Bottom nav items are VPN / Locations / Ping / Logs / Profile vs reference VPN / Add-ons / Speed Test / Help / Profile (adaptation is allowed, but "Ping"≠Speed Test and "Logs"≠Help change the product grammar) | m |
| D13 | Locations header: white (`colorSurface`) background, left-aligned 20sp title, no back chevron, no circled-? icon; spec: cream, centred 16–17sp, chevron + ? | B |
| D14 | Search is a Material filled TextInputLayout (underline grammar, `corner_small` 8dp, grey fill) — invisible against the white header and not the reference white 12dp plain field | M |
| D15 | Segmented control is outlined Material buttons with dividers, no pill track, no white selected pill | B |
| D16 | Locations rows: quality label shown on all rows; reference shows quality+signal only in Fastest, and grey ms values in Recent/Popular; country captions differ ("N locations" only, no server-count line) | M |
| D17 | Two inconsistent quality-threshold tables exist (`HomeLogic` ≤80/≤180/≤350 vs `LocationsLogic` ≤100/≤200/≤350) — same ping can be "Excellent" in one place, "Good" in another | M |
| D18 | Hero does not change when disconnected (static green); spec: grey desaturated arcs | M |
| D19 | Background `#F4F3EC` vs sampled `#F8F8EE`; secondary text `#5F6F66` vs `#6B7A70` | m |
| D20 | Toolbar (app-bar with title/actions) still sits above Home; reference home has no app bar — status bar over hero only | M |
| D21 | Server list rows keep legacy flat-row geometry (72dp text inset, 44dp square flags in list) vs reference ≈48dp rows, 26×19dp rectangular flags | M |
| D22 | Dark theme invented green-charcoal; official themes are Twilight/Midnight/Sand/Sky family (adaptation acceptable, but should derive from Midnight `#001D2F`, not green) | m |
| D23 | Dialogs/sheets/settings still carry legacy grammar (blue-era section headers recoloured, pill buttons) instead of the white-card-on-cream grammar seen in official Add-ons/Profile screens | M |
| D24 | Launcher icon background uses hero greens but no Mint; fine — but icon's green gradient (#1E6B2E→#8CC902) does not match either the hero or Mint system | m |

Fix order implied: D1/D2 (colour system), D13/D15 (locations
chrome), D6/D7/D9 (missing home elements), D5/D3/D20 (home chrome),
D10/D11/D21 (geometry), D17 (one quality table), D18 (states).

---

The 2025 redesign is described publicly as a cleaner, faster interface with a
large power button, selected-server and IP information on a small
non-interactive map, protocol and "time protected" cards on the home screen,
a speed test, smarter Smart Location (top fastest servers, recent locations,
most popular in country), and bottom navigation (VPN, Add-ons, Speed Test,
Help, Profile in the reference image).

## 1. Palette

### 1.1 Official brand palette (public brand guidelines)

| Name | Hex | Role in brand system |
| --- | --- | --- |
| ExpressVPN Red | `#DA3940` | Logo / brand accent (do not use as V2PLUS identity color) |
| Midnight | `#001D2F` | Deep ink / dark surfaces |
| White | `#FFFFFF` | Canvas, cards |
| Sand | `#F0EACF` | Warm cream secondary |
| Neon | `#D4E300` | Electric lime secondary |
| Peach | `#F4A377` | Warm secondary |
| Sky | `#B6D1D0` | Pale teal secondary |
| Blue | `#365996` | Secondary blue |
| Berry | `#7E0F53` | Secondary berry |
| Mint | `#0F866C` | Teal-green accent (power icon / "Excellent" family) |

### 1.2 Colors sampled from the reference image

JPEG sampling is approximate (compression, marketing render, iPhone frame).
Values below are measured from the supplied image; use the "adopted token"
column for implementation so the palette stays exact and consistent.

| Element | Sampled in image | Adopted V2PLUS token |
| --- | --- | --- |
| Hero outer green (top corners) | `#38AC27`–`#4AB01C` | `ev_hero_outer` `#3FAE1E` |
| Hero middle arc | `#52B413`–`#5DB900` | `ev_hero_mid` `#55B50D` |
| Hero inner arc (behind power) | `#75C100`–`#94C603` | `ev_hero_inner` `#8AC400` |
| Hero highlight / lime edge | toward `#A8D600` | `ev_hero_highlight` `#A6D200` |
| Page background (warm cream) | `#F8F8EE` dominant | `ev_background` `#F8F8EE` |
| Card surface | `#FFFFFF` / `#FEFFFF` | `ev_surface` `#FFFFFF` |
| Bottom navigation surface | `#FDFDFB` | `ev_nav_surface` `#FFFFFF` |
| Map card tint | `#D6E9E7` | `ev_map_tint` `#D8EAE7` |
| Power icon / teal accent | deep teal-green (Mint family) | `ev_accent` `#0F866C` |
| "Excellent" + signal | muted teal-green | `ev_excellent` `#0F866C` |
| Primary text | near-black green-gray | `ev_text_primary` `#12211A` |
| Secondary text | gray-green | `ev_text_secondary` `#6B7A70` |
| Hint / placeholder | light gray-green | `ev_text_hint` `#9AA79D` |
| Divider / hairline | very light warm gray | `ev_divider` `#E7E7DA` |
| Segmented control track | pale warm gray | `ev_segment_track` `#EFEFE4` |
| Selected segment | white pill | `ev_segment_selected` `#FFFFFF` |
| Search field fill | white on cream | `ev_search_fill` `#FFFFFF` |
| Logo red (reference only) | `#DA3940` family | **do not adopt** |

Key relationships, more important than any single hex:

- The hero is a **green gradient made of concentric arcs**, lightest
  (lime) at the center behind the power button and deeper green toward the
  top corners. It is not a flat fill and not a linear gradient.
- The body is **warm cream** (`#F8F8EE`), not white and not blue-gray.
  Cards are pure white on cream; separation comes from the cream gap and a
  very soft shadow, not from borders.
- Text is **green-tinted near-black**, secondary text is gray-green.
  There is no blue anywhere in the UI chrome.
- The only saturated accents are the hero greens and the deep teal
  (`#0F866C`) used for the power glyph, "Excellent", signal bars, links,
  and the selected bottom-nav item.
- Red appears only in the ExpressVPN logo outside the phones. V2PLUS must
  not import red as a UI color from this reference.

### 1.3 State colors (connected / connecting / disconnected)

The reference shows the connected state. Derive the other states from the
same system so state is readable without text:

| State | Hero | Power button | Status line |
| --- | --- | --- | --- |
| Connected | Green arcs as sampled | White disc, teal power glyph | Lock icon + "Protected \| HH:MM:SS" |
| Connecting | Green arcs, arcs gently expanding/pulsing | White disc, teal glyph rotating/pulsing | "Connecting…" + selected server |
| Disconnected | Desaturated gray-green arcs (`#9FB3A4` → `#C4D2C6`) or Midnight `#001D2F` arcs | White disc, muted glyph `#6B7A70` | "Not protected" (never green) |
| Kill-switch blocked | Amber arcs (`#D97706` family) | White disc, amber glyph | "Blocked — kill switch active" |
| Error | Muted red-gray arcs, no bright red fill | White disc, error glyph | Error text + retry action |

### 1.4 Dark-mode adaptation (proposed; not in the reference)

Keep the same hue family; do not fall back to the previous legacy blue
dark palette.

| Token | Light | Dark |
| --- | --- | --- |
| Background | `#F8F8EE` | `#0B1512` |
| Surface / card | `#FFFFFF` | `#16211C` |
| Surface variant | `#EFEFE4` | `#1E2B24` |
| Text primary | `#12211A` | `#F2F5EF` |
| Text secondary | `#6B7A70` | `#9DB0A3` |
| Text hint | `#9AA79D` | `#6E8174` |
| Divider | `#E7E7DA` | `#24332B` |
| Accent (teal) | `#0F866C` | `#2FBF9B` |
| Hero outer | `#3FAE1E` | `#1E6B2E` |
| Hero mid | `#55B50D` | `#2E8F1B` |
| Hero inner | `#8AC400` | `#5FAE00` |
| Map tint | `#D8EAE7` | `#1C2E2A` |
| Selected tint | `#E4F2E4` | `#1E3A2A` |
| Pressed ripple | black 6% | white 8% |

## 2. Screen anatomy — Home (left phone)

Proportions are relative to a ~390dp-wide phone; scale to Android dp.

1. **Hero band (top ~34% of screen).** Full-bleed green arcs: three to four
   concentric semicircular bands centered on the power button, which sits
   on the hero/body boundary. Status bar text is dark on green. A single
   small outline icon (support/assistant) sits top-end inside the hero.
   No app bar, no title, no avatar, no menu icon in the hero.
2. **Power button.** Large white circular disc (~76–84dp) overlapping the
   hero edge by half, centered horizontally. Teal power glyph (~36dp)
   centered. Soft shadow under the disc. This is the single primary action;
   everything else is secondary.
3. **Status line.** Centered under the power button: small lock icon +
   semibold "Protected" + separator + tabular timer "00:00:06" (~15–16sp).
   One line, no subtitle.
4. **Selected location card.** White rounded card (~14dp radius), full width
   minus 16dp margins, ~56dp tall. Left: rectangular flag (~28×20dp,
   slightly rounded). Middle: caption "Selected Location" (11–12sp,
   secondary) over semibold "USA - New York" (15sp). Right: "Change" text
   button (secondary/teal) + location-pin outline icon. Whole card tappable.
5. **Map card.** White/very pale teal rounded card (~14dp radius) with a
   flat, desaturated world-map illustration, a green location dot with a
   soft halo, and a small label block: flag + "USA - New York", "VPN IP:",
   the IP in teal with an external-link/refresh glyph. Non-interactive;
   purely visual confirmation. Keep it lightweight (static vector/raster,
   no map tiles, no blur) for performance.
6. **Stat cards row.** Two equal white cards side by side (~14dp radius,
   12dp gap): "Time Protected" with a large value ("<1h") + "this week" +
   a small bar chart; "Protocol" with chevron, "Selected:" caption and
   "Automatic" value. Caption labels are 11–12sp secondary; values semibold.
7. **Assistant row.** Full-width white card row: "Secure Device Assistant"
   label + chevron. Same card grammar as above.
8. **Bottom navigation.** White bar, five items (VPN, Add-ons, Speed Test,
   Help, Profile), outline icons ~22dp with 10–11sp labels; selected item
   is dark/teal with a filled or heavier icon, unselected are muted.
   Hairline on top, no shadow, labels always visible.

## 3. Screen anatomy — Locations (right phone)

1. **Header.** Cream background, back chevron left, centered semibold title
   "VPN Locations" (~16–17sp), one outline icon right (settings/filter).
   No colored app bar, no shadow.
2. **Search field.** White rounded field (~12dp radius, ~40dp tall) with
   magnifier icon and placeholder "Search for a city or country"
   (hint color). Full width minus 16dp margins.
3. **Segmented control.** Pill track in pale warm gray, two segments
   ("Recommended" / "All Locations"); selected segment is a white pill with
   teal/dark semibold label, unselected is muted text on the track.
4. **Sections.** Bold section title left (~15sp semibold) with a small
   leading icon (bolt for Fastest Servers, clock for Recent Locations,
   thumbs-up for Most Popular), and a right-aligned teal text action with
   chevron ("Top 3 (Rating)", "Last 3"). Generous space above each section
   (~20dp), tight rows inside.
5. **Server rows.** Flat rows on cream (no cards): rectangular flag left
   (~24×18dp), name 14–15sp regular/medium, optional secondary sub-line
   ("UK - London" under "Fastest Location"), right side quality label
   "Excellent" in teal (~13sp) + signal-bars icon in teal. Row height
   ~44–52dp. No visible dividers; spacing and alignment carry the list.
6. **Country groups.** Flag + country name + caption ("5 locations") +
   expand chevron right; expanding reveals city rows in the same grammar.
7. **Bottom navigation** identical to Home; VPN item selected.

## 4. Typography, radii, spacing, shadows, iconography

- **Typeface:** humanist/geometric sans (system sans on Android is fine).
  No serif in UI. Weights: semibold for titles/values/status, regular for
  rows, medium for section titles and selected labels.
- **Scale:** screen title 16–17sp semibold; status 15–16sp semibold;
  card title/value 15sp semibold; row name 14–15sp; section title 15sp
  semibold; caption/label 11–12sp secondary; bottom-nav label 10–11sp;
  quality label 13sp. Timer and ping use tabular figures.
- **Radii:** cards 14dp; search field 12dp; segmented control fully round;
  power disc fully round; flags 3–4dp; bottom sheet 20dp top; dialogs 16dp.
- **Spacing:** screen margin 16dp; card gap 12dp; card inner padding
  14–16dp; section gap ~20dp; row vertical padding 10–12dp; icon-to-text
  10–12dp. Everything on a 4dp grid.
- **Shadows:** very soft and low. Cards: 1–2dp elevation equivalent with a
  warm/green-tinted shadow color, or hairline + cream gap. Power disc:
  slightly stronger soft shadow. No colored glow, no hard drop shadows,
  no elevation on header/bottom nav (hairline only).
- **Iconography:** outline style, ~1.8dp stroke, round caps/joins
  (Lucide matches this). Icons are dark green-gray or teal, never blue.
  Flags are rectangular with slight rounding (not circular, not square).
- **Motion:** state changes are calm and short (150–250ms). Hero arcs may
  expand gently while connecting; the power glyph pulses; cards do not
  bounce. Respect reduce-motion.

## 5. Mapping to V2PLUS

| ExpressVPN element | V2PLUS adaptation |
| --- | --- |
| Green arc hero | Main screen hero band; arcs as a static vector drawable, tinted per state (connected/connecting/disconnected/kill-switch). No per-frame redraw of large gradients. |
| White power disc | Existing connect button, restyled: white disc, teal power glyph, soft shadow, centered on hero boundary. Keep pulse-ring connecting animation, recolored teal/green. |
| "Protected \| timer" | Connection status line under the button: lock/shield icon + "Protected" + session timer when connected; "Not protected" / "Connecting…" otherwise. Timer updates at most 1/s and only the text. |
| Selected Location card + Change | Selected server card: flag, "Selected server" caption, server name, "Change" opens the server list. Brand/datacenter label can sit in the caption line. |
| Map card + VPN IP | Optional visual card: static pale map tint with location dot for the selected country + protocol/IP line if known. Must not load map tiles or do network work; hide gracefully when country unknown. |
| Time Protected card | Session/weekly protected time or session traffic (up/down totals) from existing stats. |
| Protocol card | Selected server protocol (VLESS/VMess/Trojan/…) + core (sing-box/Xray/WARP); tap opens server details/settings. |
| Secure Device Assistant row | Kill switch / battery-optimization / security row linking to settings. |
| Bottom navigation (5) | V2PLUS bottom nav: VPN (home), Servers, Speed Test (ping), Logs/Help, Profile/Settings — final labels to be decided in implementation; keep five max, labels always visible. Existing drawer content moves here or stays reachable from Profile. |
| Locations search + segments | Server list screen: search field + "Recommended / All servers" segmented control (Recommended = lowest ping / recent). |
| Fastest Servers section | Top 3 by measured ping with "Excellent/Good" quality label + signal bars derived from ping. |
| Recent Locations | Recently used servers (persist last 3). |
| Most Popular / country groups | Servers grouped by country with expand/collapse and location count caption. |
| Server rows | Flag, name (single line), brand subtitle, right side quality label + signal bars; ping value kept (small, tabular) — do not hide the number users rely on. |
| Cream background + white cards | Replace legacy blue/white surfaces app-wide (settings, logs, edit token, QR, dialogs, sheets) with the palette in §1. |
| Teal accent | Replace the legacy blue accent everywhere: switches, checkboxes, links, selected states, progress, focus underline. |

### Adapt, do not copy

- Adapt: hero arcs, cream/white card system, green/teal palette roles,
  power-disc composition, sectioned locations list, bottom navigation.
- Do not copy: ExpressVPN logo/wordmark/red, its icon set, map artwork,
  "Smart Location" naming, add-on product names, or marketing copy.
- Keep V2PLUS requirements that the reference does not show: subscription
  token import (manual/clipboard/QR/deep link), ping numbers, kill switch,
  per-app tunneling, IR-direct, logs with redaction, beta updater, English
  UI, RTL support.

## 6. Performance guardrails for implementation

The owner reports the app feels slow; this redesign must not add cost:

- Hero arcs and map tint are **static drawables**, not custom views
  redrawing gradients each frame; animate only alpha/transform of the
  power disc and rings.
- No blur, no real-time shadows on scrolling rows, no map tiles/network.
- Server rows stay flat with recycled views; flag/brand icons cached;
  quality/signal derived from existing ping values, no extra probing.
- Timer/status text updates are throttled (1/s, text only).
- Bottom navigation switches fragments/screens without re-inflating the
  server list or re-running subscription/ping work.
