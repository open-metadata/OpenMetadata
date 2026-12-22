# The entity header shows six properties and the rest behind Show more

- **Status:** Accepted
- **Revisions:** v1 2026-11-27 (initial) · v2 2026-11-30 (six properties, cell width and spacing,
  link Add) · v3 2026-12-01 (32px between collapsed cells, 160px cells) · v4 2026-12-03 (empty
  read-only properties follow the persona's Show empty properties)
- **Deciders:** OpenMetadata UI maintainers
- **Guard:** `EntityHeaderProperties.test.tsx`, `HeaderPropertyField.test.tsx`,
  `EntityHeaderProperties.browser.test.tsx`
- **Related:** #19518, #39285

## Context
The entity header drew every property it had in one wrapping row: Domains, Owners, Tier,
Certification and Retention Period, then each entity type's read-only facts (type, usage, rows,
project, algorithm, …). A long row pushed the facts users look for out of view, and each property
drew its own label and empty state, so the same header mixed label sizes and empty values.

## Decision
- The header shows its first `COLLAPSED_HEADER_PROPERTY_COUNT` (6) properties and puts the rest
  behind Show more. The count is fixed, not measured from the available width.
- The order is the standard properties (Domains, Owners, Tier, Certification, Retention Period),
  then the entity type's own properties, then the time the asset last changed at its source.
- Each property is a cell keyed by a `HeaderPropertyId`. The cell draws the label, the edit
  trigger and the empty state; a property supplies its value and, when the viewer may edit it,
  its editor.
- An empty editable property shows Add, which opens its editor, to a viewer who may edit it, and
  `--` to anyone else. An empty read-only property shows `--` while the persona's Show empty
  properties is on (the default) and is left out while it is off
  (ADR:2026-11-27-persona-entity-header-stores-ordered-property-ids, v3). Add is the core `Button` in
  its `link-color` style with a plus icon: the design system has no boxed button smaller than the
  28px `xs`, and design chose a link over adding a new size.
- A cell is at most 160px wide and its value is clipped at the cell edge, so a long value never
  runs into the next cell; a long label ends in an ellipsis with a tooltip. Every label row is
  20px and every value row 28px, so all cells line up. At 240px, one long owner pushed the sixth
  cell onto a second line on a 1280px screen with the side navigation open.
- Collapsed cells sit 32px apart with no padding of their own, so the labels line up with the
  entity icon above; the row wraps in a narrow window rather than squeezing cells. The expanded
  grid keeps 24px between its columns, which are already at least 200px wide.
- Test ids stay on the cell: `header-property-<id>` for the cell, the property's own container id
  (`header-tier-container`, `header-owner-container`, …) and its editor trigger (`edit-tier`,
  `edit-owner`, `add-domain`, …) in both the empty and the set state.

## Consequences
A property past the sixth needs Show more before it is visible, so a spec or helper asserting on
it expands the header first (`expandHeaderProperties`). Changing the count or the order moves
properties in and out of view on every entity page, so revisit it only with the design.
