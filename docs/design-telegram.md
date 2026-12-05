# Telegram Android Design Reference for V2PLUS

This document records the design system of the official Telegram Android
client, as published in the `DrKLO/Telegram` repository (now
`TelegramMessenger/Telegram-Android`), and maps it onto V2PLUS design
tokens. It is the reference for making V2PLUS look and feel like Telegram:
flat surfaces, hairline dividers, dense list rows, restrained blue accent,
and short ease-out motion.

> **License note.** Telegram Android is distributed under the GNU GPL
> v2.0. This document is a design *reference only*: it records measured
> values (colors, sizes, durations) for interoperability of look and
> feel. No Telegram code, icons, fonts, or other assets are copied into
> V2PLUS. V2PLUS keeps its own Lucide icons and Roboto/system typography.
> Do not copy Telegram source or artwork into this repository.

Values below were read from the upstream sources on 2026-12-05
(master, commit `7606ec2c479e52973bb7f6bee76ce30dfa925370`):

| Source file | What it defines |
| --- | --- |
| `TMessagesProj/src/main/java/org/telegram/ui/ActionBar/ThemeColors.java` | Default (light) color for every theme key |
| `TMessagesProj/src/main/assets/day.attheme` | Bundled "Day" theme overrides |
| `TMessagesProj/src/main/assets/night.attheme` | Bundled "Night" (dark) theme |
| `TMessagesProj/src/main/assets/darkblue.attheme` | Bundled "Dark Blue" theme (closest to the V2PLUS dark palette) |
| `TMessagesProj/src/main/assets/arctic.attheme` | Bundled "Arctic Blue" theme |
| `TMessagesProj/src/main/java/org/telegram/ui/ActionBar/Theme.java` | Theme keys, selector/ripple drawable construction |
| `TMessagesProj/src/main/java/org/telegram/ui/ActionBar/ActionBar.java` | Action bar height, title treatment |
| `TMessagesProj/src/main/java/org/telegram/ui/Cells/DialogCell.java` | Chat-list row metrics |
| `TMessagesProj/src/main/java/org/telegram/ui/Cells/TextCell.java` | Settings/menu row metrics |
| `TMessagesProj/src/main/java/org/telegram/ui/Components/Switch.java` | Switch geometry and timing |
| `TMessagesProj/src/main/java/org/telegram/ui/Components/CheckBoxSquare.java` | Checkbox geometry |
| `TMessagesProj/src/main/java/org/telegram/ui/Components/FragmentFloatingButton.java` | Floating action button geometry |
| `TMessagesProj/src/main/java/org/telegram/ui/ActionBar/AlertDialog.java` | Dialog radius, padding, buttons |
| `TMessagesProj/src/main/java/org/telegram/ui/ActionBar/BottomSheet.java` | Bottom-sheet motion and padding |
| `TMessagesProj/src/main/java/org/telegram/ui/Components/CubicBezierInterpolator.java` | Motion curves |
| `TMessagesProj/src/main/java/org/telegram/messenger/AndroidUtilities.java` | Typefaces (`fonts/rmedium.ttf` = Roboto Medium for emphasis) |

Theme files (`.attheme`) store signed 32-bit ARGB integers; they are
shown here as `#AARRGGBB`. A key missing from a theme file falls back to
the `ThemeColors.createDefaultColors()` value.

## 1. Color system

Telegram's palette is built on one accent blue with two text-safe
variants, near-black text (never pure black in light mode), a ladder of
grays for secondary text, and alpha-black/alpha-white overlays for
pressed states instead of solid fills.

Brand constants (`ThemeColors.java`):

| Constant | Value | Role |
| --- | --- | --- |
| `TELEGRAM_COLOR` | `#FF229AF0` | Primary accent: switches, checkboxes, unread counters, FAB family |
| `TELEGRAM_COLOR_TEXT` | `#FF298ACF` | Accent for text on white (links, section headers, dialog buttons) |
| `DEFAULT_BLACK_TEXT` | `#FF1A1D21` | Primary text and icons in light mode |

### 1.1 Light theme (defaults + Day overrides)

| Theme key | Value | Role |
| --- | --- | --- |
| `windowBackgroundWhite` | `#FFFFFFFF` | Main background |
| `windowBackgroundGray` | `#FFF1F1F3` | Secondary/gray background |
| `graySection` | `#FFF5F5F5` (Day `#FFF6F6F6`) | Section band behind grouped rows |
| `actionBarDefault` | `#FFFFFFFF` | Action bar background (flat white, no elevation color) |
| `actionBarDefaultTitle` | `#FF1A1D21` | Action bar title |
| `actionBarDefaultSubtitle` | `#FF79817E` | Action bar subtitle |
| `actionBarDefaultIcon` | `#FF1A1D21` (Day `#FF404E56`) | Action bar icons |
| `actionBarDefaultSelector` | `#121A1D21` | Pressed/ripple overlay on action bar (≈7% black) |
| `windowBackgroundWhiteBlackText` | `#FF1A1D21` (Day `#FF333333`) | Primary row text |
| `windowBackgroundWhiteGrayText` | `#FF808384` | Secondary text |
| `windowBackgroundWhiteGrayText2` | `#FF82868A` | Subtitle/descriptor text |
| `windowBackgroundWhiteGrayText3` | `#FF999999` | Tertiary text |
| `windowBackgroundWhiteHintText` | `#FFA8A8A8` | Hint/placeholder text |
| `windowBackgroundWhiteBlueHeader` | `#FF298ACF` | Settings section header |
| `windowBackgroundWhiteBlueText4` | `#FF1C93E3` | Accent text/icons |
| `windowBackgroundWhiteBlueIcon` | `#FF379DE5` | Accent icons |
| `windowBackgroundWhiteGreenText` | `#FF26972C` | Positive/online text |
| `text_RedRegular` / `text_RedBold` | `#FFCC2929` / `#FFCC4747` | Destructive text |
| `divider` | `#FFD9D9D9` (Day/Arctic `#FFE6E6E6`) | Hairline divider |
| `listSelector` | `#0F000000` | Row pressed/ripple overlay (≈6% black) |
| `settings_listSelector` | `#1D000010` | Settings row selector |
| `windowBackgroundChecked` | `#FF229AF0` | Selected row/check background |
| `switchTrack` / `switchTrackChecked` | `#FFA6ADB3` / `#FF229AF0` | Switch track off/on |
| `switchTrackBlue` / `switchTrackBlueChecked` | `#FF78828A` / `#FF1079C4` | Blue switch variant track |
| `switchTrackBlueThumb` / `…ThumbChecked` | `#FFFFFFFF` / `#FFFFFFFF` | Switch thumb |
| `switch2Track` / `switch2TrackChecked` | `#FFF57E7E` / `#FF229AF0` | Red/green semantic switch (e.g. notifications) |
| `checkboxSquareBackground` | `#FF229AF0` | Checked checkbox fill |
| `checkboxSquareCheck` | `#FFFFFFFF` | Checkbox check mark |
| `checkboxSquareUnchecked` | `#FF737373` | Unchecked checkbox outline |
| `radioBackground` / `radioBackgroundChecked` | `#FFB3B3B3` / `#FF229AF0` | Radio button |
| `windowBackgroundWhiteInputField` | `#FFDBDBDB` | Input underline, unfocused |
| `windowBackgroundWhiteInputFieldActivated` | `#FF229AF0` | Input underline, focused |
| `dialogBackground` | `#FFFFFFFF` | Dialog/sheet background |
| `dialogBackgroundGray` | `#FFF0F0F0` | Dialog secondary background |
| `dialogTextBlack` | `#FF1A1D21` | Dialog primary text |
| `dialogTextGray2` / `dialogTextGray3` | `#FF757575` / `#FF999999` | Dialog secondary text |
| `dialogButton` | `#FF298ACF` | Dialog button text |
| `dialogButtonSelector` | `#0F000000` | Dialog button pressed overlay |
| `dialogGrayLine` | `#FFD2D2D2` | Dialog hairline |
| `dialogSearchBackground` | `#FFF2F4F5` | Search field background |
| `dialogSearchHint` / `dialogSearchIcon` | `#FF98A0A7` / `#FFA1A8AF` | Search hint/icon |
| `chats_menuBackground` | `#FFFFFFFF` | Drawer background |
| `chats_menuItemText` | `#FF444444` | Drawer item text |
| `chats_menuItemIcon` | `#FF889198` | Drawer item icon |
| `chats_menuItemCheck` | `#FF598FBA` | Drawer item check |
| `chats_menuName` / `chats_menuPhone` | `#FFFFFFFF` / `#FFFFFFFF` | Drawer header name/phone (on colored header) |
| `chats_actionBackground` | `#FF65A9E0` (Day `#FF51A2E8`) | FAB background family |
| `chats_actionPressedBackground` | `#FF569DD6` (Day `#FF368DE8`) | FAB pressed |
| `chats_actionIcon` | `#FFFFFFFF` | FAB icon |
| `chats_name` | `#FF1A1D21` | Chat-list title |
| `chats_message` | `#FF75787A` | Chat-list subtitle |
| `chats_date` | `#FF848688` | Chat-list timestamp |
| `chats_unreadCounter` | `#FF229AF0` | Unread badge |
| `chats_unreadCounterMuted` | `#FFBEC3C7` | Muted unread badge |
| `profile_title` | `#FF222222` | Profile title |
| `profile_actionBackground` | `#FFFFFFFF` | Profile action button |
| `profile_actionPressedBackground` | `#121A1D21` | Profile action pressed |

### 1.2 Dark themes (Night and Dark Blue)

Night is neutral black/gray; Dark Blue is the blue-tinted variant and
the closest relative of the current V2PLUS dark palette
(`#0E1621` / `#17212B` / `#5288C1`).

| Theme key | Night | Dark Blue | Role |
| --- | --- | --- | --- |
| `windowBackgroundWhite` | `#FF181819` | `#FF1D2733` | Main background |
| `windowBackgroundGray` | `#FF000000` | `#FF151E27` | Secondary background |
| `graySection` | `#FF0B0B0C` | `#FF141D27` | Section band |
| `actionBarDefault` | `#FF232326` | `#FF242D39` | Action bar (one step lighter than background) |
| `actionBarDefaultTitle` | `#FFFFFFFF` | `#FFFFFFFF` | Action bar title |
| `actionBarDefaultSubtitle` | `#73F2F2F2` | `#7DDBF2FF` | Action bar subtitle (alpha white) |
| `actionBarDefaultIcon` | `#FFFFFFFF` | `#FFFFFFFF` | Action bar icons |
| `actionBarDefaultSelector` | `#16FFFFFF` | `#1ECFE8FF` | Pressed overlay (alpha white/blue) |
| `windowBackgroundWhiteBlackText` | `#FFFFFFFF` | `#FFFFFFFF` | Primary text |
| `windowBackgroundWhiteGrayText` | `#6EFFFFFF` | `#FF7D8B99` | Secondary text |
| `windowBackgroundWhiteGrayText3` | `#FF868686` | `#FF7D8B99` | Tertiary text |
| `windowBackgroundWhiteHintText` | `#FF7D7D7D` | `#FF7D8B99` | Hint text |
| `windowBackgroundWhiteBlueHeader` | `#FF6CB6F8` | `#FF79C4FC` | Section header |
| `windowBackgroundWhiteBlueText` | `#FF64B5EF` | `#FF64B5EF` | Accent text |
| `windowBackgroundWhiteGreenText` | `#FF61BD67` | `#FF61BD67` | Positive text |
| `divider` | `#FF000000` | `#95000000` | Hairline (dark themes divide with black, not gray) |
| `listSelectorSDK21` | `#0DFFFFFF` | `#14E6F7FF` | Row ripple overlay |
| `windowBackgroundChecked` | `#FF2F76AB` | `#FF4E81AB` | Selected background |
| `switchTrack` | `#FF606060` | `#FF5D7484` | Switch track off |
| `switchTrackBlue` / `…BlueChecked` | `#FF68686A` / `#FF77D1FF` | `#FF58626E` / `#FF80D5FF` | Blue switch track |
| `switchTrackBlueThumb` | `#FF1E1E20` | `#FF1D2733` | Thumb off (= background) |
| `switchTrackBlueThumbChecked` | `#FF2D82C3` | `#FF4E81AB` | Thumb on |
| `checkboxSquareBackground` | `#FF64B5E5` | `#FF64B5E5` | Checked checkbox |
| `windowBackgroundWhiteInputField` | `#FF505050` | `#FF485B6F` | Input underline |
| `windowBackgroundWhiteInputFieldActivated` | `#FF6EB2EF` | `#FF6EB2EF` | Input underline focused |
| `dialogBackground` | `#FF1E1E1E` | `#FF212D3B` | Dialog/sheet background |
| `dialogTextBlack` | `#FFF6F6F6` | `#FFF6F6F6` | Dialog primary text |
| `dialogTextGray` | `#FF7D7D7D` | `#FF7D8B99` | Dialog secondary text |
| `dialogButton` | `#FF64B5EF` | `#FF64B5EF` | Dialog button text |
| `dialogButtonSelector` | `#19FFFFFF` | `#FF324156` | Dialog button pressed |
| `dialogGrayLine` | `#FF484848` | `#FF0F1012` | Dialog hairline |
| `dialogSearchBackground` | `#FF2D2D2D` | `#FF2A394B` | Search field |
| `chats_menuBackground` | `#FF242426` | `#FF1B242F` | Drawer background |
| `chats_menuPhone` | `#93C8C8C8` | `#93C0D0DD` | Drawer header secondary |
| `chats_actionBackground` | `#FF5EA0DB` | `#FF5FA3DE` | FAB background |
| `chats_actionPressedBackground` | `#FF70BCE6` | `#FF4C9AD4` | FAB pressed |
| `chats_name` | `#FFF1F1F1` | `#FFE9EEF4` | Chat-list title |
| `chats_message` | `#FF828282` | `#FF7D8B99` | Chat-list subtitle |
| `chats_date` | `#FF787878` | `#FF737F8B` | Timestamp |
| `chats_unreadCounter` | `#FF399EF3` | `#FF64B5EF` | Unread badge |
| `chats_unreadCounterMuted` | `#FF454545` | `#FF3E5263` | Muted badge |
| `profile_title` | `#FFFFFFFF` | `#FFFFFFFF` | Profile title |
| `profile_actionBackground` | `#FF4F9ADB` | `#FF61AAE1` | Profile action button |

Design rules that follow from the tables:

- **Flat, not elevated.** Background, action bar, drawer, and dialogs are
  flat fills separated by hairlines or one-step lightness changes. There
  are no card outlines and no drop shadows on rows.
- **Pressed = translucent overlay.** Ripple/selector colors are
  ≈6–10% black on light and ≈5–12% white (or tinted white) on dark,
  never a solid gray fill.
- **Accent is sparing.** Blue appears on interactive/selected elements
  and section headers only; body text stays near-black/white and gray.
- **Dark dividers are black.** In Night/Dark Blue the hairline is black
  (or alpha black) against a lighter surface, the inverse of light mode.

## 2. Typography

Telegram uses Roboto throughout; emphasis is Roboto Medium
(`AndroidUtilities.bold()` returns `fonts/rmedium.ttf`), not Roboto Bold.
Text sizes are set in dp-equivalents (they scale with the user's font
size setting in chat, but chrome sizes are fixed):

| Element | Size | Weight | Source |
| --- | --- | --- | --- |
| Action bar title | 20sp class, medium | Roboto Medium | `ActionBar.createTitleTextView` (`bold()` typeface) |
| Chat-list name | 17 (16 compact) | Medium for unread emphasis | `DialogCell` name paints |
| Chat-list message | 16 (15 compact) | Regular | `DialogCell` message paints |
| Settings/menu row title | 16sp | Regular | `TextCell` (`textView.setTextSize(16)`) |
| Settings/menu row subtitle | 13sp | Regular, gray | `TextCell` (`subtitleView.setTextSize(13)`) |
| Settings row value | 16sp | Regular, accent/gray | `TextCell` value view |
| Dialog body | 16dp class | Regular | `AlertDialog` paints |

Letter spacing is 0 everywhere; hierarchy comes from size, weight
(regular vs. medium), and the gray ladder — not from tracking or caps.

## 3. Layout metrics

### 3.1 Action bar (`ActionBar.getCurrentActionBarHeight`)

| Context | Height |
| --- | --- |
| Phone portrait | **56dp** |
| Phone landscape | 48dp |
| Tablet | 58dp (46dp glass button + 6dp × 2) |

- Back/menu button touch width: 54dp.
- Title is left-aligned, vertically centered, 8dp vertical padding;
  subtitle sits in the lower half when present.
- No elevation shadow: separation from content is the background color
  step and, where needed, a 1px hairline (`dialogShadowLine`
  `#12000000` family).

### 3.2 Chat-list row (`DialogCell`)

| Metric | Value |
| --- | --- |
| Row height | **70dp** default, 76dp three-line layout, +1px separator |
| Avatar | **52dp** circle |
| Avatar inset | start ≈8–10dp, top 9–11dp |
| Text start (`messagePaddingStart`) | **72dp** from row start (avatar + gap) |
| Name | 17/16, single line, ellipsized |
| Message | 16/15, single line (two lines in three-line layout) |
| End padding | ≈14dp before timestamp/badge column |
| Divider | 1px hairline, inset to the text start (72dp), not full-bleed |

Rows are full-bleed list items on the window background — no cards, no
corner radius, no inter-row gap. Selection/pressed state is the
`listSelector` overlay across the whole row.

### 3.3 Settings/menu row (`TextCell`)

| Metric | Value |
| --- | --- |
| Row height | **50dp** (`heightDp = 50`), +1px divider |
| Title / subtitle | 16sp / 13sp, 2–4dp between lines |
| Icon | leading, vertically centered, text follows after icon gap |
| Divider | 1px, inset aligned with text when an icon is present |

### 3.4 Drawer and profile header

- Drawer background is a flat fill (`chats_menuBackground`): white in
  light, one step lighter than the window in dark (`#FF242426` Night,
  `#FF1B242F` Dark Blue).
- The profile header sits on a colored/gradient band
  (`chats_menuTopBackground` family) with white name
  (`chats_menuName`) and alpha-white phone/username
  (`chats_menuPhone`, ≈76% white in Day `#C3FFFFFF`).
- Menu items use `chats_menuItemText` `#FF444444` with muted icons
  `#FF889198` in light mode; item rows follow the 50dp `TextCell`
  rhythm with the `listSelector` pressed overlay.

### 3.5 Dialogs and bottom sheets

| Metric | Value | Source |
| --- | --- | --- |
| Dialog corner radius | **20dp** (12dp for the blurred-window variant) | `AlertDialog` background draw |
| Dialog button row padding | 16dp horizontal, 4dp bottom | `AlertDialog` buttons layout |
| Dialog button text padding | 12dp horizontal | `AlertDialog` button views |
| Dialog title/message padding | 16–24dp class | `AlertDialog` |
| Bottom-sheet title padding | 21dp horizontal (16dp compact), 6–14dp top, 8dp bottom | `BottomSheet` |
| Bottom-sheet container padding | 8dp top/bottom | `BottomSheet` |
| Bottom-sheet max width | min(500dp, 80% of smaller display side) on large screens | `BottomSheet` measure |

Sheets and dialogs share `dialogBackground`; buttons are text-only
accent labels with the `dialogButtonSelector` ripple — no filled
buttons, no outlines.

### 3.6 Floating action button (`FragmentFloatingButton`)

| Metric | Value |
| --- | --- |
| Size | **48dp** circle (56dp "big" variant) |
| Margin | 20dp from end edge, 14dp from bottom |
| Background | `featuredStickers_addButton` / `chats_actionBackground` blue family |
| Pressed | `…Pressed` darker blue, same circle |
| Icon | white (`chats_actionIcon`) |
| Sub-button | 48dp, 18dp corner radius, inset 6dp, `listSelector` pressed |

The FAB is a plain circle with a color-change pressed state; Telegram
does not use a Material elevation shadow ramp for it.

### 3.7 Switch and checkbox

Switch (`Components/Switch.java`):

| Metric | Value |
| --- | --- |
| Track | 31dp wide × 14dp tall, fully rounded |
| Thumb | 20dp circle, travels 17dp |
| Ripple | 18dp radius around thumb |
| Toggle animation | 200ms (progress + icon), ease-out family |
| Colors | track `switchTrack`→`switchTrackChecked`, thumb white; blue variant `switchTrackBlue*`; semantic variant `switch2Track*` |

Checkbox (`Components/CheckBoxSquare.java`):

| Metric | Value |
| --- | --- |
| Box | 18dp square |
| Corner radius | 4dp outer, 3dp inner cutout |
| Check | white stroke on `checkboxSquareBackground` |
| Unchecked | `checkboxSquareUnchecked` outline |

## 4. Motion

Curves (`CubicBezierInterpolator`):

| Name | Cubic bézier | Use |
| --- | --- | --- |
| `DEFAULT` | (0.25, 0.1, 0.25, 1) | General transitions |
| `EASE_OUT` | (0, 0, 0.58, 1) | Entrances |
| `EASE_OUT_QUINT` | (0.23, 1, 0.32, 1) | Emphasized entrances, icon visibility (380ms in Switch) |
| `EASE_IN` | (0.42, 0, 1, 1) | Exits |
| `EASE_BOTH` | (0.42, 0, 0.58, 1) | Symmetric state changes |
| `EASE_OUT_BACK` | (0.34, 1.56, 0.64, 1) | Playful overshoot (badges, checks) |
| `EmphasizedDecelerate` | PathInterpolator (0.05, 0.7, 0.1, 1) | Material emphasized entrances |
| `EmphasizedAccelerate` | PathInterpolator (0.3, 0, 0.8, 0.15) | Material emphasized exits |

Durations observed in components:

| Interaction | Duration |
| --- | --- |
| Switch toggle | 200ms |
| Bottom-sheet show/hide | 200–320ms (220ms settle, 320ms dim) |
| Dialog shadow/enter | 150–190ms |
| Ripple/pressed | Platform ripple, `listSelector` color |

Motion is short (≤320ms), transform/alpha only, and ease-out dominant.
Nothing bounces except small badge/check overshoots (`EASE_OUT_BACK`).

## 5. Mapping to V2PLUS tokens

Current V2PLUS values are from `app/src/main/res/values/themes.xml`,
`colors.xml`, and `dimens.xml`. "Telegram target" is the value to adopt
when restyling a surface; keep the existing token names.

### 5.1 Colors

| V2PLUS token | Current light | Telegram light | Current dark | Telegram dark (Dark Blue) |
| --- | --- | --- | --- | --- |
| `colorSurface` / window background | `#FFFFFF` | `#FFFFFF` ✓ | `#17212B` | `#1D2733` |
| `android:windowBackground` | `#FFFFFF` | `#FFFFFF` ✓ | `#0E1621` | `#151E27` (gray bg) |
| `colorOnSurface` (primary text) | `#000000` | `#1A1D21` | `#FFFFFF` | `#FFFFFF` ✓ |
| `colorOnSurfaceVariant` (secondary text) | `#707579` | `#808384` | `#7F91A4` | `#7D8B99` |
| `colorPrimary` (accent) | `#2481CC` | `#229AF0` fill / `#298ACF` text | `#5288C1` | `#64B5EF` text, `#5FA3DE` fill |
| `colorSecondary` | `#2AABEE` | `#379DE5` icon blue | `#64B5EF` | `#64B5EF` ✓ |
| `colorOutlineVariant` (divider) | `#E6E6E6` | `#E6E6E6` ✓ (Day) | `#101921` | `#000000` alpha-black hairline |
| `colorSurfaceVariant` | `#F1F1F1` | `#F1F1F3` / `graySection #F5F5F5` | `#242F3D` | `#242D39` (action bar step) |
| `colorError` | `#D93025` | `#CC2929` | `#FF6B6B` | `#EB5E5E` family |
| `drawerBackground` | `#F2F5F8` | `#FFFFFF` flat | `#131E29` | `#1B242F` |
| `bottomBarBackground` | `#EAF1F8` | `#FFFFFF` + hairline | `#1B2836` | `#242D39` |
| Selected row (`selectedConfBg*`) | `#E3F0FA` | `listSelector #0F000000` overlay; checked `#229AF0` accents | `#2B5278` | `#4E81AB` checked family |
| Ripple/pressed (new token) | — | `#0F000000` | — | `#14E6F7FF` |

Notes:

- V2PLUS light primary `#2481CC` sits between Telegram's fill
  `#229AF0` and text `#298ACF`; it is a reasonable single-token
  compromise. If split, use fill `#229AF0` for switches/FAB/badges and
  text `#298ACF` for links/section headers/dialog buttons.
- The main deltas are primary text (`#000000` → `#1A1D21`), secondary
  text (`#707579` → `#808384` light / `#7D8B99` dark), and flat
  white/one-step surfaces instead of tinted drawer/bottom-bar fills.
  The soft header/drawer gradients are a V2PLUS addition; Telegram
  headers are flat. Keep gradients only where already approved, and
  keep their endpoints within the flat colors above.
- Add an explicit ripple token (`#0F000000` light, `#14E6F7FF` dark)
  and use it for row, drawer-item, and dialog-button pressed states.

### 5.2 Geometry and typography

| V2PLUS token | Current | Telegram | Guidance |
| --- | --- | --- | --- |
| `toolbar_height` | 60dp | 56dp portrait | Move to 56dp; title 20sp medium, left-aligned |
| `drawer_width` | 288dp | ≈280–300dp class | Keep 288dp |
| `drawer_avatar_size` | 48dp | 52dp chat avatar | 52dp in drawer header |
| `server_row_min_height` | 80dp | 70dp chat row | 70–76dp flat row if cards are dropped |
| `server_flag_size` | 44dp | 52dp avatar | Keep 44dp square flag, or 48–52dp for avatar parity |
| Text start inset | 16dp screen padding | 72dp (avatar rows) | Align row text/divider to flag end + 12dp |
| `app_row_min_height` | 72dp | 50dp settings row | Denser 50–56dp rows for settings/per-app |
| `icon_size` | 22dp | 24dp class icons, 54dp touch | Keep 22dp glyph, ≥48dp touch |
| `corner_small/medium/large/xlarge` | 12/16/20/28dp | Dialog 20dp, checkbox 4dp, sheet top ≈20dp class | Dialog/sheet = `corner_large` (20dp); rows square |
| `fab_size` | 68dp | 48dp (56dp big) | Connect button is a hero control; keep larger, but flat circle, pressed = darker blue, no shadow |
| `elevation_fab` | 0dp | No shadow ramp | ✓ already Telegram-like |
| `elevation_drawer` | 16dp | Flat + scrim | Reduce; separation by scrim/hairline |
| Server name | 15sp medium | 17/16 medium | 16sp medium |
| Body | 14.5sp | 16sp row title | 15–16sp for row titles |
| Caption/subtitle | 12sp | 13sp subtitle | 13sp, gray ladder |
| Letter spacing | 0–0.02 | 0 | Set 0 |

### 5.3 Components

| Component | Telegram pattern | V2PLUS application |
| --- | --- | --- |
| Server list | Flat full-bleed rows, 1px inset divider, selector overlay, no cards/gaps | Replace card rows with flat rows, or keep cards only as a deliberate deviation |
| Settings | 50dp `TextCell` rows, blue section headers, hairline dividers | Preference rows 50–56dp, section header `colorPrimary` text variant |
| Switch | 31×14dp track, 20dp thumb, 200ms | Material switch tinted `switchTrack*`; do not enlarge |
| Checkbox | 18dp, 4dp radius | Per-app selection checkboxes |
| Dialog | 20dp radius, text buttons, selector ripple | Update sheet/dialogs: radius 20dp, text-button actions |
| Bottom sheet | `dialogBackground`, 21dp title padding, 200–320ms ease-out | Clipboard/update sheets |
| Drawer | Flat bg, colored profile band, white name + alpha-white secondary, 50dp items, muted icons | Drawer header band + flat item list |
| FAB/connect | Flat circle, darker pressed blue, white icon, no shadow | Connect button states follow `chats_action*` |
| Badges/pills | Solid accent pill, white text (`chats_unreadCounter`) | Ping pill: accent/gray solid, white text |
| Search field | `dialogSearchBackground` rounded fill, gray hint/icon | Logs/per-app search |

## 6. Adoption checklist

1. Primary text `#1A1D21` light; secondary text `#808384` light /
   `#7D8B99` dark; hint `#A8A8A8` / `#7D8B99`.
2. Flat surfaces: white action bar/drawer/bottom bar in light; one-step
   lighter action bar/drawer in dark; hairline dividers (`#E6E6E6`
   light, black hairline dark).
3. Ripple token `#0F000000` / `#14E6F7FF` on every tappable row, drawer
   item, and dialog button.
4. Toolbar 56dp, title 20sp Roboto Medium, letter spacing 0.
5. Rows: 70dp server rows / 50dp settings rows, text and divider
   aligned to the leading visual, no card gaps.
6. Dialogs/sheets 20dp radius, text-only accent buttons.
7. Switch/checkbox geometry and colors as in §3.7.
8. Motion ≤320ms, ease-out curves from §4, transform/alpha only,
   reduce-motion respected.
