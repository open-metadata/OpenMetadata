# The entity header shows six properties and the rest behind Show more

- **Status:** Accepted
- **Revisions:** v1 2026-11-27 (initial) · v2 2026-11-30 (six properties, cell width and spacing, link Add)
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
- An empty read-only property is not shown. An empty editable property shows Add, which opens
  its editor, to a viewer who may edit it, and `--` to anyone else.
- Test ids stay on the cell: `header-property-<id>` for the cell, the property's own container id
  (`header-tier-container`, `header-owner-container`, …) and its editor trigger (`edit-tier`,
  `edit-owner`, `add-domain`, …) in both the empty and the set state.

## Consequences
A property past the sixth needs Show more before it is visible, so a spec or helper asserting on
it expands the header first (`expandHeaderProperties`). Changing the count or the order moves
properties in and out of view on every entity page, so revisit it only with the design.

## Amendment

**v2, 2026-11-30.** After design review:
- The count is six, not five. The filename keeps "five" because a record is never renamed.
- Cells sit 24px apart with no padding of their own, so the labels line up with the entity icon
  above. The row still wraps in a narrow window rather than squeezing cells.
- A cell is at most 240px wide, and its value is clipped at the cell edge, so a long value never
  runs into the next cell. A long label ends in an ellipsis with a tooltip. Every label row is
  20px and every value row 28px, so all cells line up.
- Add is the core `Button` in its `link-color` style with a plus icon. The design system has no
  smaller boxed button than the 28px `xs`, and design chose a link over adding a new size.

**v3, 2026-12-01.** The collapsed row spaces cells 32px apart, not 24px, so six short values do not
read as one cramped line. The expanded grid keeps 24px between its columns, which are already at
least 200px wide. A cell is at most 160px wide, not 240px: with the side navigation open on a
1280px screen, one long owner at 240px pushed the sixth cell onto a second line.
