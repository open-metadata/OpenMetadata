# Styles for tiptap-rendered DOM stay in an unlayered CSS file

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** Harshit Shah
- **Guard:** `yarn tw-guard` (no `--om-*` in the file) and `yarn token-audit` (colours are tokens); reviewer for the layering
- **Related:** open-metadata/openmetadata-collate#8288, ADR:2026-12-08-less-migration-keeps-what-a-fresh-page-load-shows

## Context
The block editor's LESS styled DOM that React never renders with a `className`: ProseMirror
content (`h1`–`h5`, `p`, `table`, `code`, lists), node views wrapped by tiptap, drag handles that
`BlockAndDragHandle` creates with `document.createElement`, tippy popups, `::selection` and the
`::-webkit-media-controls-*` pseudo-elements. Tailwind utilities live in a cascade layer, and
every unlayered rule beats every layered one. Moving only some of these rules to `tw:` would let
the remaining unlayered ProseMirror rules (for example `.tiptap.ProseMirror p { margin-top }`)
override them, so node views would change look depending on which rules moved. Collate also
styles its handlebars nodes through `.om-handlebars*`, `.handlebars-item`,
`.suggestion-menu-wrapper` and `.block-editor-wrapper--bar-menu`.

## Decision
- `components/BlockEditor/block-editor.css` holds every rule that targets tiptap-rendered DOM,
  unlayered, with the selectors the LESS compiled to, so specificity and order are unchanged.
- Values read Tailwind bridge and theme variables (`--tw-text-color-*`, `--tw-background-color-*`,
  `--tw-spacing`, `--tw-radius-*`). `--theme-*` stays where the LESS used it: it is the
  user-configured brand colour.
- Components that own their markup and sit outside that cascade (`BlockMenu`, the math equation
  node) use `tw:` classes.
- When a surface's background follows dark mode, the same rule sets the flipping text colour,
  because `body` uses the non-flipping `--tw-color-text-primary`.

## Consequences
The editor loses its LESS without moving any element's place in the cascade. The file is the one
place to restyle editor content; new styling for React-owned editor chrome still goes on the
component as `tw:` classes. Revisit when tiptap content is styled through a layered `@layer`
stylesheet, or when ProseMirror rules no longer need to beat other unlayered CSS.
