# A persona's entity header is an ordered list of property ids on its page

- **Status:** Accepted
- **Revisions:** v1 2026-11-27 (initial) · v2 2026-11-30 (only single-line custom property types
  can be pinned) · v3 2026-12-01 (Show empty properties keeps empty read-only properties as a dash)
  · v4 2026-12-03 (panel does not reuse CustomPropertyPicker)
- **Deciders:** OpenMetadata UI maintainers
- **Guard:** `EntityHeaderProperties.utils.test.ts`, `useHeaderCustomProperties.test.tsx`,
  `EntityHeaderProperties.test.tsx`, `CustomizeEntityHeader.spec.ts`
- **Related:** #19518

## Context
Which metadata matters in an entity header differs by organization and by persona. The header drew a
fixed set (Domains, Owners, Tier, Certification, Retention Period, then entity-specific read-only
facts), and custom properties were only reachable on their own tab. Personas already store a `Page`
per entity type in their document store entry, so the header choice belongs there too.

## Decision
- `Page.entityHeader` (`system/ui/page.json`) holds `properties`, an ordered array of property ids,
  and `showEmptyProperties` (default `true`). Unset means the page type's default header: its
  standard properties in their built-in order, no custom properties.
- A standard property id is a `HeaderPropertyId` value (`owners`, `tier`, …); a custom property id
  is `extension.<propertyName>`. Ids are stored, not labels, so renaming a label never breaks a
  saved header; renaming an id does, so ids are never renamed.
- Ids the entity type does not have are skipped when drawing, not removed from the saved list, so a
  custom property that is still loading, or one re-created under the same name, keeps its place.
- With `showEmptyProperties` on, an empty property shows: Add when the viewer may edit it, a dash
  otherwise. With it off, no empty property shows. This replaces, while empty properties are
  shown, the rule in `ADR:2026-11-27-entity-header-shows-six-properties-behind-show-more` that an
  empty read-only property is not shown (v3 below).
- A header equal to the page type's default is stored as unset, so Reset puts the persona back on
  the default and later default properties reach it. Applying an unchanged header changes nothing.
- The customize panel is a `Popover` from the Customize Header button, docked to the viewport's
  top-right corner at full height, not the `SlideoutMenu` drawer: the design asks for a floating
  panel over the page, the way the prompt input's menus open, and `SlideoutMenu` is a flush,
  full-height drawer.
- The header shows the first `COLLAPSED_HEADER_PROPERTY_COUNT` (6) shown properties and puts the
  rest behind "Show N more"
  (ADR:2026-11-27-entity-header-shows-six-properties-behind-show-more).

## Consequences
The customize page and the entity page must build the same property catalog for a type, or a
property missing from the panel is silently dropped from every header saved there. A new header
property needs a new `HeaderPropertyId`; it stays out of personas that saved a header before it
existed until they pin it. Changing the collapse count moves properties in and out of view on every
page, so revisit it only together with the design.

## Amendment

**v2, 2026-11-30.** After design review, only custom properties whose value fits on one line can
go in the header: String, Integer, Number, Email, Date, Date & Time, Time, Timestamp, Duration,
Time Interval, single-select Enum, Hyperlink and Entity Reference (`HEADER_CUSTOM_PROPERTY_TYPES`).
Markdown, Table, SQL Query, Entity Reference List, a multi-select Enum, and any type added later
cannot. The list is an allowlist, so a new type stays out of the header until it is added on
purpose.

The panel lists the others under "Can't be shown in header" with a disabled switch and a tooltip
naming the supported types, so a persona admin sees why they cannot be pinned. The header never
draws one, even if a saved header lists its id: that header was saved before the type was limited,
or through the API, and the id stays stored but unused.

**v3, 2026-12-01.** With **Show empty properties** on (the default), an empty read-only property
(Type, Rows, Created Time, …) shows a dash instead of being hidden, so every pinned property keeps
its place in the header on every entity and the header matches the panel's list. This replaces
`ADR:2026-11-27-entity-header-shows-six-properties-behind-show-more`'s "an empty read-only
property is not shown" whenever empty properties are shown; with them hidden, every empty property
is left out, as before. Usage is left out entirely for a viewer without `ViewUsage`, so a missing
permission never reads as an empty value.

**v4, 2026-12-03.** The Customize Header panel does not reuse `CustomPropertyPicker`. That picker
orders custom properties only, as laid-out cards, and reorders them with react-dnd, which has no
keyboard path. The header list mixes standard and custom properties, marks where Show more begins,
lists the types it cannot show, and must reorder from the keyboard, so it uses a react-aria
`GridList` with `useDragAndDrop`.
