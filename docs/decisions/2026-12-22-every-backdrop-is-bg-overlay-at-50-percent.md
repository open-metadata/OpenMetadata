# Every backdrop is `bg-overlay` at 50%, and the light scrim is the primary text colour

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** karanh37 (design review of open-metadata/OpenMetadata#41258)
- **Guard:** `modal.theme.test.tsx` and `slideout-menu.test.tsx` (`backdrop`)
- **Related:** ADR:2026-12-04-creation-drawers-are-slideout-menu-guide-variants (its light and dark
  scrim are replaced here); open-metadata/openmetadata-collate#9741

## Context
Backdrops had drifted: modals were `bg-overlay/70` (60% in dark), the default slideout and the
mobile nav 70%, the floating slideout 30%, and hand-rolled overlays used `slate-900/45` and
`black/30`. The same drawer could look heavy in one place and nearly bare in another. Design review
asked for one backdrop everywhere.

## Decision
- Every backdrop (core `Modal`'s `ModalOverlay`, `SlideoutMenu` in every variant, the mobile nav, and
  any hand-built overlay) is `tw:bg-overlay/50`. A caller does not override its colour or opacity.
- Light mode sets `--color-bg-overlay` to the primary text colour (`text-primary`, `gray-900`), so changing that token changes the light backdrop too.
- Dark mode keeps `--color-bg-overlay` near-black (`gray-950`).

## Consequences
Light-mode backdrops now follow `text-primary`: a change to that token is also a backdrop change, and should be checked on an open modal and drawer. The floating drawer's backdrop gets darker than the guide's "light scrim", and modals get lighter
than before, so drawers and modals match in both themes. A new overlay should use core
`ModalOverlay` or `SlideoutMenu` rather than its own `fixed inset-0` div; when it cannot, it uses
`tw:bg-overlay/50`.
