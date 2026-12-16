# TapTrak design system

A calm, light interface: cool paper background, white cards with hairline borders, one
vivid blue for actions, and pale tinted circles that give each kind of thing its colour.
Large type for the page title, quiet grey for everything secondary. It is drawn from three
references: a notes list (bordered cards, tinted icon circles, the "Create tag" pill and
"NEW" badge), a task day view (the ink card, teal accent, generous rows) and a meetings
home (two-tone greeting, stat tiles, status pills). The page background stays plain: no
gradients or glows.

Everything below lives in `app/src/main/res`: colours in `values/colors.xml` (dark in
`values-night/colors.xml`), sizes in `values/dimens.xml`, components as styles in
`values/themes.xml` and shapes in `drawable/`. The HTML report uses the same values as CSS
variables in `RunReport.CSS`. Change a token there, not in a layout.

## Colour

| Token | Light | Dark | Use |
|---|---|---|---|
| `background` | `#F4F5F8` | `#0F1013` | The page |
| `surface` | `#FFFFFF` | `#1A1B20` | Cards, fields |
| `surface_muted` | `#EFF1F5` | `#23252B` | Stat tiles, an icon chip with nothing to say |
| `outline` | `#E6E8EE` | `#2B2D34` | 1dp card and field borders |
| `text_primary` | `#17181C` | `#F2F3F5` | Titles and body |
| `text_secondary` | `#737985` | `#9CA2AE` | Captions, the second line of a row |
| `text_tertiary` | `#A2A7B2` | `#6C727D` | Hints, idle icons |
| `primary` / `primary_tint` | `#3461F5` / `#E9EFFF` | `#7090FF` / `#1E2646` | Actions, links, chips |
| `accent` / `accent_tint` | `#12A5BE` / `#E1F4F7` | `#3CC4DA` / `#12313A` | Secondary highlight |
| `ink` / `on_ink` | `#1C1D21` / white | inverted | Selected chips, the floating panel |
| `success`, `warning`, `danger`, `violet` + `_tint` | | | Status, and icon chip pairs |

Colour pairs: a glyph or text in `X` always sits on `X_tint`. One accent per screen does the
talking; the rest is greyscale.

## Type

Framework fonts only (`sans-serif`, `sans-serif-medium`), so the APK stays small.

| Style | Size | Weight | Use |
|---|---|---|---|
| `Text.Display` | 32sp, −0.02 tracking | medium | Page titles. A second line in `text_secondary` makes the two-tone greeting |
| `Text.Headline` | 20sp | medium | Sheet and dialog titles |
| `Text.Title` | 16sp | medium | Row titles, section headings |
| `Text.Body` | 15sp | regular | Paragraphs |
| `Text.Caption` | 13sp | regular, `text_secondary` | Second lines, hints |
| `Text.Stat` | 24sp | medium | Numbers in stat tiles |
| `Badge` | 11sp | medium, +0.04 tracking | Status pills |

## Space and shape

Spacing steps: 4, 8, 12, 16, 20, 28dp (`space_xs` … `space_xxl`). Screen edges are 20dp,
sections are 28dp apart, rows pad 16dp at the start and 12dp elsewhere.

Radii: cards 20dp, fields and tiles 16dp, buttons, chips and badges are full pills. Cards
use a 1dp `outline` border and no shadow; only the floating panel is raised.

## Components

| Component | Style / drawable | Notes |
|---|---|---|
| Card | `Card` / `bg_card` | White, 20dp, hairline border. Group rows inside one card |
| List row | `ListRow` | Icon chip, title and caption, then a switch or chevron. 68dp minimum |
| Icon chip | `IconChip` / `bg_icon_chip` | 40dp circle. Set `backgroundTint` to a `_tint` and `tint` to its colour |
| Stat tile | `Tile` / `bg_tile` | Muted rounded box: a `Text.Stat` number over a caption. Three in a row |
| Field | `Field` / `bg_field` | 52dp, 16dp radius, optional leading icon in `text_tertiary` |
| Primary button | `Button.Primary` / `bg_button_primary` | 56dp blue pill, white label. Disabled is `button_disabled` |
| Tonal button | `Button.Tonal` / `bg_button_tonal` | 48dp pill, `primary` on `primary_tint`. Secondary actions next to the primary one |
| Bottom navigation | `NavItem`, `NavIcon`, `NavLabel` / `bg_nav` | Surface bar with a hairline on top. The selected tab's icon sits in a `primary_tint` pill |
| Run chip | `bg_run_chip` | 36dp pill; ink with white text when selected, outlined otherwise |
| Thumbnail | `Thumb` / `bg_thumb` | Screenshot clipped to 12dp corners on `surface_muted` |
| Viewer | `Theme.TapTrak.Viewer`, `bg_viewer_pill` | `viewer_bg` in both themes so screenshots read true. Hotspots: blue opens a screen, amber changes in place, grey untried |
| Chip | `Chip` / `bg_chip` | 36dp tinted pill for secondary actions ("Open report") |
| Badge | `Badge` / `bg_pill` | Small status pill: `success` "Complete", `warning` "Unfinished" |
| Text action | `TextAction` | A bare blue link under the main button |
| Floating panel | `bg_overlay`, `OverlayButton` | Ink pill, 24dp radius, round translucent buttons |

## Where it's used

- Main screen, two tabs on a bottom bar:
  - Capture: two-tone title and a "Ready" badge, the setup rows (only while something is
    missing), the app card, the last run card (badge, reason, three stat tiles, action chips),
    the limit field and the option rows. The ways to start stay at the bottom, above the bar:
    the tonal Continue and Start from a screen side by side, then the primary button.
  - Library: a card per app with its icon, runs and a strip of four thumbnails.
- Gallery: run chips, stat tiles, share chips, then sections of a three-column grid of
  thumbnails, "Needs a look" first.
- Viewer: dark, the screenshot fitted, round arrow buttons and the Tap targets pill.
- App picker: display title, search field with icon, each app as its own card.
- Floating panel during a run.
- HTML report: same palette and radii; filters and badges are already pills.
