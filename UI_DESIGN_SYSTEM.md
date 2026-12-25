# ClipBridge — UI Design System

## Color Tokens

| Role | Dark Theme | Light Theme |
| :--- | :--- | :--- |
| Primary Background | `#090E1B` | `#F5F7FB` |
| Secondary Background | `#111827` | `#EDF2F9` |
| Card Background | `#172235` | `#FFFFFF` |
| Elevated Surface | `#202D43` | `#EDF2F9` |
| Primary Accent | `#3987F6` | `#1769D2` |
| Secondary Accent | `#61A5FF` | `#3987F6` |
| Primary Text | `#F5F7FB` | `#172033` |
| Secondary Text | `#9BA9BD` | `#68768A` |
| Success | `#20C997` | `#12A67A` |
| Warning | `#F5B942` | `#C98A12` |
| Error | `#EF5350` | `#D93E3B` |
| Divider | `#29364A` | `#E1E7F0` |

Users can switch between **System default**, **Light**, and **Dark** in Settings (applied consistently across all Activities and XML system-bar colors).

## Typography (Native Android Roboto)
- Large screen title: `28sp` (compact `24sp`)
- Section heading: `18sp` (compact `16sp`)
- Card heading: `16sp`
- Body: `14–15sp`
- Supporting text / captions: `12–13sp`
- Restrained weight hierarchy (`sans-serif` regular + `sans-serif-medium` for titles/buttons; minimal bold).

## Spacing & Shape
- Base grid: `8dp` (`4 / 8 / 12 / 16 / 20 / 24dp`).
- Card corner radius: `16–20dp` (`16dp` compact, `18dp` expanded).
- Pill buttons / chips: `99dp` or `14dp` for standard full-width actions.
- Hairline dividers: `1px` (`divider` token).
- No excessive drop shadows, decorative circles, or gradients.

## Reusable Components (`AppleUiComponents` & `DesignTokens`)
- Primary button (`primaryButton`) & secondary button (`secondaryButton`)
- Subtle status pill (`statusPill` with accessible text + colored indicator dot)
- Device card, Clipboard preview card, Content-type badge
- Empty state view, Loading indicator, Confirmation dialogs
- 3-destination Bottom Navigation bar (`Connect`, `History`, `Settings`)
- Soft press feedback (`attachSoftPress`), respecting reduced-motion settings when present.
