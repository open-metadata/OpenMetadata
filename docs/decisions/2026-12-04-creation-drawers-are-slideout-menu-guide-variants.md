# Creation drawers are SlideoutMenu's guide variants and ignore backdrop clicks

- **Status:** Accepted; amended for conversations by ADR:2026-12-16-the-conversation-drawer-is-the-floating-slideout
- **Revisions:** v1 2026-12-04 (initial) · 2026-12-16 in AI mode the conversation drawer is `floating`, not `default`; `default` stays for previews, filters and classic-mode feeds · 2026-12-21 `SlideoutMenu.Header` owns the header type: a 16/500 title and a 14/400 subtitle · 2026-12-22 the light and dark scrims are replaced by the one `bg-overlay/50` backdrop (ADR:2026-12-22-every-backdrop-is-bg-overlay-at-50-percent) · 2026-12-23 the tag, classification and profiler settings drawers moved to `floating`; `GlossaryTermRelationSettings` and `IntakeFormDesignerModal`, which had already moved, left the list below too
- **Deciders:** karanh37
- **Guard:** `slideout-menu.test.tsx` (`guide variants`); `useDrawer.test.tsx`
  (`stays open on a backdrop click by default`); `reviewer` for the one-drawer rule
- **Related:** open-metadata/openmetadata-collate#9323

## Context
The design team's side drawer guide fixes one anatomy for every creation drawer: a floating
(inset 12px, radius 16, light scrim) or attached (edge to edge, dark scrim) container, a 72px
header with icon, title, subtitle, actions and an inline close, a 24px-padded scrolling body, and a
72px footer, with edge shadows while the body hides content. Most of the app's create/edit flows
share one drawer stack, `useFormDrawer` in `components/common/atoms/drawer`, built on core
`SlideoutMenu`; a few still compose their own `SlideoutMenu` header and footer. A separate `ApplicationDrawer` component was considered and dropped: it would have
been a second drawer beside both of them.

## Decision
- The guide lives in core `SlideoutMenu` as `variant="floating"`. `variant="default"` is unchanged
  and stays the panel for previews, feeds and filters. The guide's attached container is added as
  a variant with the first flow that needs it, not before (no core API without a production
  caller).
- `useDrawer` (and so `useFormDrawer` and every create/edit flow) renders `floating`. The Alerts
  add/edit drawer, which composes `useDrawerHeader` on its own `SlideoutMenu`, passes it too.
- `useDrawer`'s `closeOnBackdrop` defaults to `false`: a backdrop click no longer closes a form
  drawer. Esc and the close button do. A form drawer holds unsaved input, and a stray click outside
  must not discard it. A caller with nothing to lose passes `closeOnBackdrop: true`.
- `floating` defaults to 560px, so a form drawer that passes no `width` grows from the old 400px
  (`max-w-100`) to the guide's 560px.
- Form drawer widths stay `FORM_DRAWER_WIDTH_WITH_HINT` / `_WITHOUT_HINT` (80vw / 60vw) rather than
  the guide's 560 / 980px, because the Data Quality form needs a ~772px column.

## Consequences
Not yet covered, to move onto `useFormDrawer` or the `floating` variant in follow-ups:
`AddCustomProperty` and `LearningResourceForm`. Until then they keep the default variant and still
close on a backdrop click.

Edge shadows follow `SlideoutMenu.Content`'s scroll. In Form Hint drawers the form column scrolls
instead, so those drawers show the header and footer borders without the shadows.

New creation flows get the guide by using `useFormDrawer`; no flow builds its own header or footer.
A new drawer concept extends `SlideoutMenu` with a variant rather than adding a component. Revisit
the widths if the forms are redesigned to fit 560px.

## Amendment

2026-12-21: each drawer composed its own header type, so the sizes drifted: `useDrawerHeader` set
16/500, the Ask Collate chat drawer 16/600, the dashboard provenance panel 16/700 over a 12px
subtitle. `useDrawerHeader`'s title, an `h4`, also took the app's legacy heading margin (0.5em), which
grew its header to about 84px. `SlideoutMenu.Header` now takes `title`, `subtitle` and `icon` and
renders the business process drawer's type: a 16/500 title and a 14/400 secondary subtitle, each on
one line, with the heading margin cleared, so a header with a subtitle is 76px plus its border. The title names the
dialog. `useDrawerHeader`, and so every `useFormDrawer` drawer, passes its header through them. A
drawer that composes its own header moves onto the props rather than restating the sizes. Guard:
`slideout-menu.test.tsx` (`header title and subtitle`).
