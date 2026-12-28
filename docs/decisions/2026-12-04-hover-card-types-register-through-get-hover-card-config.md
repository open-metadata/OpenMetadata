# Hover-card types register through `EntityUtilClassBase.getHoverCardConfig`, and a config returns data

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial); v2 2026-12-04 (the registry loads on the first card; family is a separate synchronous method); v3 2026-12-10 (a downstream build names its own types with no page)
- **Deciders:** Shrabanti Paul
- **Guard:** `EntityUtilClassBase.test.ts` (`isPagelessEntityType`), `hoverCard.utils.test.ts` (configs as plain functions), `EntityPopOverCard.test.tsx` (table config vs minimal card), `hoverCardViewMore.utils.test.ts` (View more), `useEntityHoverCard.test.tsx` (config loads once; a failed load gives the minimal card), `bundle:check` (`EntityDetailPage` route budget); reviewer
- **Related:** open-metadata/openmetadata-collate#9183, ADR:2026-12-03-hover-card-data-lives-in-react-query, ADR:2026-11-06-floating-overlays-sit-on-bg-floating

## Context

The entity hover card (`EntityPopOverCard`) shows a different face per entity type. OpenMetadata
ships configs for its own types, and Collate has types OpenMetadata does not know (knowledge pages,
AI agents and others). Collate builds against this repository's sources and already customises
entity behaviour by subclassing `EntityUtilClassBase` in `EntityUtilClassCollate.ts`. Without a
fixed extension point, each distribution would fork the popover to add its types.

## Decision

- A type's hover card is described by a `HoverCardConfig` (`utils/entity/hover-card/hoverCard.types.ts`):
  the `fields` its GET-by-FQN requests, `toCard`, optional `liveFacts`, an optional `fetch` when
  `getEntityByFqn` has no handler for the type, and an optional `viewMoreHref`.
- **The registry is asynchronous.** `EntityUtilClassBase.getHoverCardConfig(entityType)` returns a
  `Promise`; the base method loads OpenMetadata's `HOVER_CARD_CONFIGS` with `import()`.
  `EntityUtilClassBase` is imported by nearly every route, and the design has 64 types: a static
  registry made every route carry every config. `useEntityHoverCard` resolves the config through
  React Query (stale time `Infinity`), so a session loads it once, on the first card it opens; the
  entity request waits for it. A config that fails to load leaves the type on the minimal card.
- **The family colour is synchronous and separate:** `EntityUtilClassBase.getHoverCardFamily(entityType)`
  reads `HOVER_CARD_FAMILY_BY_TYPE`, because the card's frame is drawn before anything loads. The
  config has no `family`. It has no `tone` either: no type sets one yet, and the quality types
  (phase 5) decide how a status-driven wash reaches the frame.
- **A downstream build registers its types by overriding both methods** and returning
  `super.getHoverCardConfig(entityType)` / `super.getHoverCardFamily(entityType)` for any type it
  does not handle, so OpenMetadata's types and later additions keep working there. Its configs
  should load lazily too (an `import()` in its override), for the same reason.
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
- The configs chunk loads before any entity request, so a dependency only a live fact needs (the
  incident API, the severity helpers) still sits behind its own `import()`, as `hoverCard.facts.ts`
  does, and the first card does not wait for it.
- A type with no config renders the minimal card (name, type and path, then the description, owners
  and tags the entity carries); it is never blank.

## Consequences

Adding a type is one config and one registration, with no change to the popover or its eight call
sites, and no route grows with it. The first card of a session waits for one small chunk before
its entity request; its header shows from the FQN meanwhile. Renaming `getHoverCardConfig` or
`getHoverCardFamily`, or changing `HoverCardConfig` or `HoverCardView`, is a breaking change for
Collate and needs a matching Collate change. A config cannot render custom JSX; a
type that needs a visual the view cannot express gets a new `HoverCardView` field, drawn in
`EntityHoverCardBody`.

## Amendment — 2026-12-10: a downstream build names its own types with no page

Collate has hover cards for types that have no page of their own (a skill, an MCP connection) or
whose page is found by id while a chat link carries a name (an AI agent, an AI dashboard). A
markdown link to one used to fall through to `getEntityLink`'s Table route, a page that does not
exist.

- `EntityUtilClassBase.isPagelessEntityType(entityType)` decides whether a reference keeps its card
  but does not navigate. The base answers for OpenMetadata's list (test definition, incident, Data
  Insights chart, the AI types, memory, task, announcement, learning resource), minus any type
  `hasEntityLink` routes.
- A downstream build adds its own types by overriding it and falling back to `super`, and lists
  them in `getEntityTypes` so `#<type>/<fqn>` links are parsed at all. The card's View more, built
  from the loaded entity, is how a reader reaches the page.
- Removing or renaming `isPagelessEntityType` is a breaking change for Collate.

