# Hover-card types register through `EntityUtilClassBase.getHoverCardConfig`, and a config returns data

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** Shrabanti Paul
- **Guard:** `hoverCard.utils.test.ts` (configs as plain functions), `EntityPopOverCard.test.tsx` (table config vs minimal card), `EntityPopOverCard.utils.test.ts` (View more), `bundle:check` (`EntityDetailPage` route budget); reviewer
- **Related:** open-metadata/openmetadata-collate#9183, ADR:2026-12-03-hover-card-data-lives-in-react-query, ADR:2026-11-06-floating-overlays-sit-on-bg-floating

## Context

The entity hover card (`EntityPopOverCard`) shows a different face per entity type. OpenMetadata
ships configs for its own types, and Collate has types OpenMetadata does not know (knowledge pages,
AI agents and others). Collate builds against this repository's sources and already customises
entity behaviour by subclassing `EntityUtilClassBase` in `EntityUtilClassCollate.ts`. Without a
fixed extension point, each distribution would fork the popover to add its types.

## Decision

- A type's hover card is described by a `HoverCardConfig` (`utils/entity/hover-card/hoverCard.types.ts`):
  `family`, optional `tone` (quality types only), the `fields` its GET-by-FQN requests, `toCard`,
  optional `liveFacts`, and an optional `fetch` when `getEntityByFqn` has no handler for the type.
- `EntityPopOverCard` resolves the config only through `EntityUtilClassBase.getHoverCardConfig(entityType)`.
  OpenMetadata's configs live in `HOVER_CARD_CONFIGS`, which the base method reads.
- **A downstream build registers its types by overriding `getHoverCardConfig`** and returning
  `super.getHoverCardConfig(entityType)` for any type it does not handle, so OpenMetadata's configs
  and later additions keep working there.
- **`toCard` returns plain `HoverCardView` data, never React.** `EntityHoverCardBody` (with `EntityHoverCardDetails`) is the one place
  that draws a view into `ContextCard` slots (it also picks the icon, from
  `searchClassBase.getEntityIconMapper()`). Configs stay unit-testable as plain functions, and the
  card looks the same whichever distribution supplied the config.
- **View more** comes from the config: its `viewMoreHref(fqn)` when it has one (a column opens its
  table's schema tab), otherwise `getEntityLink(entityType, fqn)`, which a downstream build already
  overrides to route its own types. A type with no config gets View more only when `hasEntityLink`
  is true for it, so a type with no route never falls through to the Table route. A downstream
  build that wants View more on the minimal card for a type it routes must also override
  `hasEntityLink` and fall back to `super`.
- **A config module stays light.** `EntityUtilClassBase` is imported by nearly every route, so
  everything a config imports statically loads on all of them. A dependency only a live fact or a
  `fetch` needs (a date library, another REST module, a component's helpers) is imported with
  `import()` inside that loader, as `hoverCard.facts.ts` is; the synchronous parts (`toCard`,
  `viewMoreHref`, `pills`) import only light helpers. A downstream build's configs follow the same
  rule.
- A type with no config renders the minimal card (name, type and path, then the description, owners
  and tags the entity carries); it is never blank.

## Consequences

Adding a type is one config and one registration, with no change to the popover or its eight call
sites. Renaming `getHoverCardConfig` or changing `HoverCardConfig` or `HoverCardView` is a breaking
change for Collate and needs a matching Collate change. A config cannot render custom JSX; a
type that needs a visual the view cannot express gets a new `HoverCardView` field, drawn in
`EntityHoverCardBody`.
