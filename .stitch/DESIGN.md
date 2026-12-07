---
name: DSHN Native Mobile Design System
colors:
  background: '#f6f7fb'
  on-background: '#141824'
  surface: '#ffffff'
  surface-dim: '#eceff6'
  surface-bright: '#ffffff'
  surface-container-lowest: '#ffffff'
  surface-container-low: '#f9fafd'
  surface-container: '#f2f4f9'
  surface-container-high: '#eceff6'
  surface-container-highest: '#e5e9f2'
  surface-variant: '#eef1f7'
  on-surface: '#141824'
  on-surface-variant: '#5b6475'
  inverse-surface: '#262a35'
  inverse-on-surface: '#f2f4f9'
  outline: '#a5adbd'
  outline-variant: '#e4e8f0'
  surface-tint: '#4d6bfe'
  primary: '#4d6bfe'
  on-primary: '#ffffff'
  primary-container: '#e5eaff'
  on-primary-container: '#15206b'
  inverse-primary: '#7c93ff'
  secondary: '#5a6787'
  on-secondary: '#ffffff'
  secondary-container: '#e9edf7'
  on-secondary-container: '#1b2540'
  tertiary: '#0e8c7e'
  on-tertiary: '#ffffff'
  tertiary-container: '#d3f5ef'
  on-tertiary-container: '#07342e'
  error: '#e5484d'
  on-error: '#ffffff'
  error-container: '#ffe8e8'
  on-error-container: '#7a1b1e'
  success: '#16a34a'
  success-container: '#ddf7e5'
  on-success-container: '#0b3b1e'
  warning: '#d97706'
  warning-container: '#fff1d6'
  on-warning-container: '#4a2a04'
  terminal-bg: '#14161c'
  terminal-fg: '#e6eaf2'
typography:
  display-md:
    fontFamily: Plus Jakarta Sans
    fontSize: 24px
    fontWeight: '700'
    lineHeight: 32px
    letterSpacing: -0.02em
  title-lg:
    fontFamily: Plus Jakarta Sans
    fontSize: 20px
    fontWeight: '600'
    lineHeight: 28px
    letterSpacing: -0.015em
  title-md:
    fontFamily: Plus Jakarta Sans
    fontSize: 16px
    fontWeight: '600'
    lineHeight: 24px
    letterSpacing: -0.01em
  body-base:
    fontFamily: Plus Jakarta Sans
    fontSize: 15px
    fontWeight: '400'
    lineHeight: 22px
    letterSpacing: '0'
  body-sm:
    fontFamily: Plus Jakarta Sans
    fontSize: 13px
    fontWeight: '400'
    lineHeight: 19px
    letterSpacing: '0'
  label-pill:
    fontFamily: Plus Jakarta Sans
    fontSize: 12px
    fontWeight: '600'
    lineHeight: 16px
    letterSpacing: 0.01em
  code-mono:
    fontFamily: JetBrains Mono
    fontSize: 12px
    fontWeight: '500'
    lineHeight: 18px
    letterSpacing: '0'
rounded:
  sm: 8px
  DEFAULT: 14px
  md: 16px
  lg: 20px
  xl: 24px
  full: 9999px
spacing:
  unit: 4px
  xs: 4px
  sm: 8px
  md: 16px
  lg: 22px
  xl: 28px
  gutter: 12px
  margin-mobile: 16px
---

# Design System: DSHN Native Mobile
**Project ID:** 10300258433640136518

## 1. Visual Theme & Atmosphere

DSHN is a native Android developer agent workstation that balances quiet consumer polish with surgical engineering clarity. Its atmosphere is **airy, crisp, and tactile** — built on a cool mist-tinted alabaster canvas (`#F6F7FB`) where pure white modular cards (`#FFFFFF`) rest inside whisper-thin structural hairlines (`#E4E8F0`) rather than heavy drop shadows. Every surface mirrors the calm precision of the existing Chat home screen and Context Inspector popup: generous breathing room, deliberate visual hierarchy through weight and tonal tinting, and zero decorative noise.

Status communication is immediate yet restrained. High-signal telemetry — runtime health, bundled pnpm availability, permission tiers, token rates, and device bridge states — surfaces through soft pastel pill badges with crisp status dots and tabular monospace readouts. Deep charcoal ink (`#141824`) anchors readability on light surfaces, while the interactive Ubuntu terminal introduces a dedicated obsidian viewport (`#14161C`) framed cleanly inside the light chrome so code output pops with unmistakable contrast.

## 2. Color Palette & Roles

### Primary Foundation
- **Cool Alabaster Canvas** (`#F6F7FB`) — Root mobile scaffold background across all secondary screens
- **Pure Porcelain Surface** (`#FFFFFF`) — Primary grouped cards, section panels, modal sheets, and active segmented tabs
- **Soft Slate Trough** (`#F2F4F9`) — Nested summary panels, segmented control tracks, inactive input fills, and code preview wells
- **Mist Indigo Tint** (`#EEF2FF`) — Hero identity banners and highlighted feature callouts
- **Whisper Hairline** (`#E4E8F0`) — 1px structural card borders and subtle inset list dividers

### Accent & Interactive
- **DeepSeek Cobalt** (`#4D6BFE`) — Single primary brand accent for CTAs, active tabs, selected chips, section labels, and focus rings
- **Cobalt Wash** (`#E5EAFF`) — Tonal button fills, icon badge wells, and info status pills
- **Deep Indigo Ink** (`#15206B`) — High-contrast text inside Cobalt Wash containers

### Typography & Text Hierarchy
- **Obsidian Slate Ink** (`#141824`) — Primary headings, row titles, and active values (never pure `#000000`)
- **Cool Graphite** (`#5B6475`) — Secondary descriptions, subtitles, helper captions, and inactive icons
- **Muted Pewter** (`#A5ADBD`) — Tertiary timestamps, placeholders, and disabled indicators

### Functional States & Terminal
- **Emerald Ready** (`#16A34A`) on **Mint Mist** (`#DDF7E5`) with **Forest Ink** (`#0B3B1E`) — Healthy runtime, enabled plugins, signed-in credentials, fast speed indicators
- **Amber Caution** (`#D97706`) on **Warm Cream** (`#FFF1D6`) with **Umber Ink** (`#4A2A04`) — Restart required, permission warnings, starting states
- **Crimson Alert** (`#E5484D`) on **Blush Wash** (`#FFE8E8`) with **Garnet Ink** (`#7A1B1E`) — Destructive actions, errors, Host Root uid=0 warning border
- **Terminal Obsidian** (`#14161C`) with **Frost Mono** (`#E6EAF2`) — Embedded Linux shell viewport and log inspection blocks

## 3. Typography Rules

### Hierarchy & Weights
- **Font Pairing**: Clean geometric humanist sans-serif (`Plus Jakarta Sans` / native CJK sans fallback) paired with `JetBrains Mono` for package names, Linux container paths, port endpoints, checksums, and numeric telemetry. Never use `Inter` or serif fonts.
- **Top Bar & Hero Titles**: `20px–24px` SemiBold (`600`), tight tracking (`-0.015em`), paired with concise `12.5px` Cool Graphite subtitles.
- **Section Eyebrow Headers**: `13px` SemiBold (`600`) in DeepSeek Cobalt (`#4D6BFE`) or Cool Graphite (`#5B6475`), left-aligned `6px` inset above grouped cards.
- **Row Titles & Body**: `15px–16px` Medium (`500`) for primary interactive labels; `13px–14px` Regular (`400`) with relaxed `1.45×` line height for explanatory copy.
- **Telemetry & Specs**: Monospace tabular figures (`12px–13px`) for versions, sizes, ports, paths, and speeds.

### Spacing Principles
- Strict `4px` base grid (`8px` tight pairs, `12px` inner card gaps, `16px` screen horizontal margins, `20px–24px` vertical spacing between card groups).

## 4. Component Stylings

### Top Navigation Bar
- Clean flat top bar matching the Cool Alabaster Canvas (`#F6F7FB`), left back button (`48px` touch target), title + compact status subtitle, and up to two quiet circular icon actions on the right.

### Grouped Cards & Hero Headers
- **Hero Summary Card**: Generously rounded (`24px`), Mist Indigo Tint (`#EEF2FF`) or Pure Porcelain (`#FFFFFF`) with `1px` Whisper Hairline border, combining a `40px–48px` rounded-square brand/section icon badge, title/version metadata, and compact horizontal status pills.
- **Grouped Settings List**: Pure Porcelain (`#FFFFFF`), `20px` rounded corners, `1px` Whisper Hairline border, flat elevation, with `1px` inset dividers (`56px` left indent when rows have icon badges).
- **Row Icon Badges**: Soft `36px` rounded-square (`11px` radius) tonal wells (`#F2F4F9` or `#E5EAFF` / state container tint) cradling a `18px–20px` crisp rounded vector icon — creating immediate scannability across Settings, Plugins, Environment, and Device Bridge.

### Buttons, Chips & Switches
- **Primary Action Button**: DeepSeek Cobalt (`#4D6BFE`) solid fill, pure white label, `14px` corner radius, flat without glow, `48px` comfortable tap height.
- **Secondary / Tonal Button**: Cobalt Wash (`#E5EAFF`) or Soft Slate (`#F2F4F9`) fill, or `1px` hairline outline with `14px` radius.
- **Status Pills**: Full pill (`9999px`), compact `9px × 4px` padding, optional `7px` leading status dot, SemiBold `12px` label.
- **Segmented Control**: Soft Slate Trough (`#F2F4F9`) rounded `12px` track with `3px` padding and Pure Porcelain (`#FFFFFF`) active pill segment (`10px` radius, whisper elevation).

### Inputs & Banners
- **Text Fields**: Clean `14px` rounded container, `1px` Whisper Hairline stroke turning DeepSeek Cobalt (`#4D6BFE`) on focus, label clearly visible, monospace text for URLs/keys/paths/commands.
- **Contextual Alert Banners**: Rounded `16px` tinted surfaces (`#E5EAFF` / `#FFF1D6` / `#FFE8E8`) with leading status icon, crisp title + concise action button inline or full-width below.

### Terminal & Code Viewports
- **Terminal Surface**: Rounded `18px` Terminal Obsidian (`#14161C`) panel with subtle inner padding (`12px`), frosted monospace scrollback lines, and a compact dark-or-neutral extra-key ribbon (`ESC`, `TAB`, `CTRL`, `^C`, `^D`, arrows) directly above a rounded input dock.

## 5. Layout Principles

- **Mobile-First Single Column**: `390px–412px` reference width with `16px` horizontal screen padding and `48px` minimum tap targets for every interactive row, switch, chip, and button.
- **Progressive Disclosure**: High-frequency actions and live status sit at the top of each screen; advanced diagnostics, raw logs, and destructive controls are grouped cleanly at the bottom with explicit confirmation dialogs.
- **Visual Consistency with Main Chat Screen**: Every secondary screen shares the exact surface colors, hairline borders, DeepSeek Cobalt accent, and rounded pill language of the untouched Chat screen so navigating from Chat → Drawer → Settings / Plugins / Terminal / Device Bridge / Setup feels like one unified flagship product.

## 6. Design System Notes for Stitch Generation

### Anti-Patterns (Strictly Banned)
- Never use neon purple/blue glow shadows or dark cyberpunk gradients.
- Never use pure black (`#000000`) or generic `Inter` font.
- Never crowd 3 equal stat cards into a cramped narrow mobile row — stack or use clean asymmetric 2-slot summary headers.
- Never fabricate fake telemetry numbers or placeholder AI buzzwords ("Next-Gen", "Elevate", "Seamless").
- Never place decorative floating elements overlapping text or controls.
