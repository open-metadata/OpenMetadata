# Drawer

## Metadata

| | |
| --- | --- |
| **Name** | Drawer |
| **Category** | Application / overlay |
| **Status** | Stable |
| **Styles** | [`src/styles/components/drawer.less`](../../src/styles/components/drawer.less) |
| **Component** | `@openmetadata/ui-core-components` → `SlideoutMenu` (new work; create/edit forms through the app's `useFormDrawer`); Ant Design `Drawer` (legacy, `.feed-drawer` / `.custom-drawer-style`) |

## Overview

**Use when** a task or detail needs a focused side surface without leaving the
page — entity previews, activity feeds, filters, create/edit forms.

**Don't use when** the interaction blocks the whole flow and demands a decision
— use a modal. Don't use for passing tooltips or menus.

## Anatomy

```
   scrim (--om-color-bg-overlay @ --om-z-overlay)
   ┌─────────────────────────────┐
   │ Title                  [✕]  │ ← header: title + close icon, bottom shadow
   ├─────────────────────────────┤
   │ body — padding space-16     │ ← scrollable content (overflow-x hidden)
   │ …                           │
   ├─────────────────────────────┤
   │            [Cancel] [Save]  │ ← footer: sticky, top shadow
   └─────────────────────────────┘
     ↑ panel slides in from the right edge
```

Parts: **scrim/overlay**, **panel** (surface), **header** (title + close icon),
**body**, **footer**.

## Tokens used

| Part | Token |
| --- | --- |
| Body padding | `--om-space-16` |
| Header / footer stacking | `--om-z-1` |
| Scrim / overlay | `--om-color-bg-overlay`, `--om-z-overlay` |
| Panel surface | `--om-color-bg-primary` (semantic default) |
| Title (legacy) | LESS `.text-sm()` (14px) `@font-regular`; footer `.text-xl()` (20px) `@font-semibold` |

## Props / API (core-components `SlideoutMenu`)

| Prop | Values |
| --- | --- |
| `isOpen` / `onOpenChange` | boolean / `(open) => void` (from AriaModalOverlayProps) |
| `isDismissable` | boolean — click scrim to close |
| `width` | `number \| string` — panel max-width |
| `children` | `ReactNode` or `({ close }) => ReactNode` |
| `dialogClassName` | string |
| `variant` | `'default'` (bare panel) \| `'floating'` \| `'attached'` (side drawer guide) |
| Slots | `SlideoutMenu.Trigger`, `.Content`, `.Header` (`onClose`), `.Footer` |

## States

| State | Treatment |
| --- | --- |
| Closed | panel off-canvas (translated past right edge), scrim hidden |
| Open | panel at rest; scrim `--om-color-bg-overlay` at `--om-z-overlay` |
| Enter / exit | slide + fade — see [Motion](../foundations/motion.md) |
| Footer sticky | top shadow separates actions from scrolled body |
| Dismiss | scrim click / Esc when `isDismissable` |

## Creation drawers (`variant="floating" | "attached"`)

The side drawer guide's anatomy for create/edit forms. `useFormDrawer` (app,
`components/common/atoms/drawer`) renders `floating` and does not close on a
backdrop click unless `closeOnBackdrop` is set.

| Part | Floating | Attached |
| --- | --- | --- |
| Container | inset 12px, radius 16, 1px border, `shadow-2xl` | edge to edge, square, left border |
| Scrim | `bg-overlay/30` | `bg-overlay/70` |
| Width | `width` prop (default 560) from 768px; full width below | same |
| Header | 72px min, `py-4 pl-6 pr-5`, bottom border, inline close; shadow once the body scrolls | same |
| Body (`.Content`) | `p-6`, 24px gap, the only scroller (Form Hint drawers scroll the form column instead, so they get no edge shadows) | same |
| Footer | 72px min, `px-6 py-4`, top border; shadow while content is below | same |

See ADR:2026-12-04-creation-drawers-are-slideout-menu-guide-variants.

## Code example

```tsx
import { SlideoutMenu } from '@openmetadata/ui-core-components';
<SlideoutMenu isOpen={isOpen} width={480} onOpenChange={setIsOpen}>
  <SlideoutMenu.Header onClose={onClose}>{t('label.detail-plural')}</SlideoutMenu.Header>
  <SlideoutMenu.Content>{children}</SlideoutMenu.Content>
</SlideoutMenu>;
```

## Cross-references

- [Menu](menu.md) · [Pagination](pagination.md) · [Button](button.md)
- Foundations: [Elevation](../foundations/elevation.md), [Motion](../foundations/motion.md), [Color](../foundations/color.md)
