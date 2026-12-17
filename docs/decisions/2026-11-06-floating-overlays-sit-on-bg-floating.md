# Floating overlays sit on bg-floating with a visible overlay shadow; modals and drawers keep bg-overlay-surface

- **Status:** Accepted
- **Revisions:** v1 2026-11-06 (initial) · v2 2026-12-03 (`ContextCard` draws its own surface on `bg-surface`, fixes its slot limits and is a static preview; `HoverCard` gains `unstyled`) · v3 2026-12-04 (`ContextCard.Strip` below the card on a tinted frame) · v4 2026-12-07 (an empty owner row shows `--`, like a failed fact) · v5 2026-12-11 (links in the card are live: ADR:2026-12-11-the-entity-hover-card-links-what-it-names)
- **Deciders:** Harshit Shah, design review
- **Guard:** `theme-contract.test.js`, `popover.test.tsx`, `dropdown.theme.test.tsx`, `field-doc-popover.test.tsx`, `hover-card.test.tsx`, `context-card.test.tsx`; reviewer
- **Related:** open-metadata/openmetadata-collate#7322, ADR:2026-10-12-dark-mode-targets-ai-mode-core-surfaces-only, ADR:2026-11-05-nested-cards-sit-one-step-off-their-panel

## Context

In AI-mode dark, core popovers, dropdown menus, select listboxes, date pickers and hover cards used
`bg-overlay-surface` (gray-800), the same surface as modals and slideouts. A menu opened from a drawer
(e.g. the Classification "Add Tag" drawer) blended into it. Their shadow (`shadow-lg`, 8% near-black)
is invisible on dark and barely shows on white. A first fix restyled the popover from the caller and
was reverted, since caller overrides of core drift from other usages. Lifting overlays to gray-700
(`bg-raised`) was tried and judged too large a visual shift in design review.

## Decision

- A dedicated `bg-floating` token: white in light, `#2b2f37` in dark (gray-800 mixed with 4% white),
  a subtle step above the gray-800 drawer/modal surface. It is separate from `bg-raised` because
  `bg-raised` is also the dark hover fill of secondary buttons and lineage nodes.
- Every floating core overlay uses `bg-floating` + `shadow-raised` + `outline-secondary_alt`:
  `Popover` (and its arrow), `Dropdown` menu, the select `Popover` (Select, ComboBox, MultiSelect,
  TagSelect, Autocomplete), `HoverCard`, `DatePicker`, `DateRangePicker`, `FieldDocPopover`,
  `ConfirmPopover`'s arrow. Date pickers keep no outline: it leaked past their rounded corners (#36707).
  `FieldDocPopover` keeps its `border-secondary` edge.
- `shadow-raised` is the overlay shadow in both themes, used only by floating overlays. Light:
  near-black at 14 / 8 / 6%. Dark: black at 50 / 30 / 30%, same geometry. Tailwind inlines shadow
  values into the utility, so the dark value is applied by `.dark-mode .tw\:shadow-raised` in
  `globals.css` rather than a token override.
- **Light-mode exception.** The styling rule freezes light mode. Design review deliberately changes
  one light value: the floating-overlay shadow (`shadow-raised`), because 8% near-black barely shows
  on white. Light surfaces, and every other light shadow, stay as they were.
  `theme-contract.test.js` pins the new values.
- Modals and slideouts keep `bg-overlay-surface` + `shadow-overlay`.
- `Popover` and `HoverCard` set `dark:text-primary`. They portal to `body`, which sets no text colour,
  so inherited copy (a `Typography` paragraph) was black on the dark surface. Light keeps inheriting.
- App menus that cannot be core components (quill-mention, tiptap/tippy) use the same surface by
  colour: `bg-floating` / `var(--tw-background-color-floating)`.

## Consequences

Light overlay surfaces are unchanged (white); light overlays get a slightly deeper shadow. Secondary
buttons inside an overlay hover to `bg-raised` (gray-700), which stays distinct from `bg-floating`, so
no overlay-specific hover rule is needed. The surface step in dark is small (~1.2:1 against
gray-800); the shadow carries most of the lift. Revisit if the dark surface ladder changes.

## Amendment — 2026-12-03: the entity hover card draws its own surface

The entity hover card (`ContextCard`, opened by `ContextHoverCard`) is not a plain floating panel.
Its design gives each entity family a colour wash at the top of the card, and the wash only reads
against the card colour, not against `bg-floating`.

- `ContextCard` sits on `bg-surface`, with `linear-gradient(180deg, utility-<colour>-50 0,
  bg-surface 120px)` over it, `radius-3xl`, `shadow-lg`, and a 1px edge drawn as
  `outline-1 -outline-offset-1 outline-secondary` (the design's inset box-shadow edge thins out and
  can vanish in Safari, see the borders rule in `openmetadata-ui-core-components/CLAUDE.md`). The colour
  is the family's (data assets `blue`, services `gray-blue`, governance `blue-light`, people
  `purple`, quality `indigo`, AI `fuchsia`, apps and content `pink`); only quality cards pass a
  status `tone` (`error`, `warning`, `success`) that replaces it.
  The icon tile is `utility-<colour>-100` with the glyph in `-600`, one step darker than the wash
  so it stays visible against it in light mode.
- `HoverCard` takes `unstyled`, which drops its padding, `bg-floating`, outline, radius and
  `shadow-raised` so the content can draw its own surface. `ContextHoverCard` is the only caller;
  it renders no arrow, since an arrow filled with `bg-floating` would not match the wash.
- Plain popovers, menus and the default `HoverCard` keep `bg-floating` + `shadow-raised` +
  `outline-secondary_alt` as decided above.
- The card's slot limits are fixed in the component, not per entity type, so callers order their
  data by priority and the card cuts it: at most 4 summary pills (a pill with no value is hidden; a
  failed fact shows `--`, never 0), 2 relationship rows (empty rows are hidden first; the owner row
  of a data asset stays and shows `—`), 2 chips per row and then `+N`, 3 owner avatars and then
  `+N`, and a path of up to 3 segments (deeper paths keep the first and the last two, with `…`
  between them). Times are relative under 7 days and a date after that. The constants live in
  `context-card.utils.ts`; `context-card.test.tsx` and `context-card.utils.test.ts` pin each one.
- **The card is a static preview.** It already sits in a hover card, so nothing inside it opens
  another overlay or navigates. The card enforces this itself rather than relying on each child:
  every descendant has `pointer-events: none` except the card's own controls, which carry
  `data-card-control`: **View more** (shown when the description is clamped; it leads to the entity
  page) and the pager's arrows. So a chip, badge, avatar or caller-supplied node with a link,
  tooltip or registered hover card stays inert, whoever renders it, and the pointer falls through to
  the card surface, which keeps the hover card open. The card's own slots also drop their
  tooltips (a cut title, path or pill value ends in an ellipsis; `14.2K`, `--` and "40 min ago"
  show no exact value), and the owner row passes `Owner interactive={false}`, which also takes the
  owner links out of the tab order. The full path and a failed fact's reason stay as screen-reader
  text. Text inside the card cannot be selected with the mouse. `context-card.test.tsx` ("ContextCard
  is static") pins the rule; the app's `EntityPopOverCard.browser.test.tsx` checks it in a browser.

The gradient reads the `--tw-color-utility-*` and `--tw-background-color-surface` variables, the
ones the colour utilities compile to. The raw `--color-*` theme variables resolve to nothing in
light mode, which silently drops the gradient; `context-card.test.tsx` fails if a wash class uses
them.

## Amendment — 2026-12-04: a strip below the card

`ContextCard.Strip` shows a one-line notice, such as the entity's most severe open incident, below
the card rather than inside it. The card sits in a frame (`context-card-frame`) that carries the
width, radius and `shadow-lg`; with a strip, the frame is tinted `utility-<tone>-100` and the strip's
text and icon use the tone's `text-*-primary` / `fg-*-primary`. The card's own surface, wash and
outline edge are unchanged. The strip holds text only, so the static-preview rule still holds.
`context-card.test.tsx` ("ContextCard.Strip") pins the placement and the tint.

## Amendment — 2026-12-07: an empty owner row shows `--`

The owner row of a data asset that has no owner shows `--`, not `—`, so the card has one empty
value: the one a failed fact shows, and the one `Owner` shows everywhere else in the app. The card
no longer passes `placeHolder` to `Owner`, which falls back to its own `--`. Pills with no value are
still hidden and other empty rows are still dropped. `context-card.test.tsx` ("no owner: the owner
row stays with a dash") pins it.

## Amendment — 2026-12-11: links in the card are live

The static-preview rule of the 2026-12-03 amendment is narrowed by
ADR:2026-12-11-the-entity-hover-card-links-what-it-names. A link (`a[href]`) inside the card takes
the pointer and the keyboard, as `[data-card-control]` does, and the owner row passes
`Owner interactive="links"` (profile links, no owner hover card) in place of `interactive={false}`.
Everything else in the card stays inert, so no second overlay opens over it.
