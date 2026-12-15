# Entity hover cards

Hovering or keyboard-focusing an entity link (`EntityPopOverCard`) opens a hover card: the core
`ContextCard` inside `ContextHoverCard`. What the card shows for each entity type comes from a
**hover-card config**.

## Where things live

| What | File |
|---|---|
| Config and view types | `src/utils/entity/hover-card/hoverCard.types.ts` |
| The registry, and the Table and Column configs | `src/utils/entity/hover-card/hoverCard.configs.ts` |
| The other data asset configs (topic … worksheet) | `src/utils/entity/hover-card/dataAssetHoverCard.configs.ts` |
| Services (13 kinds, one config), database, schema, ingestion pipeline | `src/utils/entity/hover-card/serviceHoverCard.configs.ts` |
| Governance: domain, data product, glossary, glossary term, classification, tag, data contract, policy, ontology concept | `src/utils/entity/hover-card/governanceHoverCard.configs.ts` |
| People: user, team, role, persona, bot | `src/utils/entity/hover-card/peopleHoverCard.configs.ts` |
| Quality: test case, test suite, test definition, incident, KPI, alert, Data Insights chart | `src/utils/entity/hover-card/qualityHoverCard.configs.ts` |
| AI: LLM model, MCP server, AI application, prompt template, context memory | `src/utils/entity/hover-card/aiHoverCard.configs.ts` |
| Apps and collaboration: app, task, announcement, knowledge page, learning resource | `src/utils/entity/hover-card/appHoverCard.configs.ts` |
| The owner hover card (`UserPopOverCard`, for owner chips and avatars): the user or team card with a profile link as its title | `src/components/common/PopOverCard/UserPopOverCard.tsx` |
| Entity → card mapping, live-fact merging | `src/utils/entity/hover-card/hoverCard.utils.ts` |
| Family colour per type (read synchronously by `getHoverCardFamily`) | `src/utils/entity/hover-card/hoverCard.constants.ts` |
| Live-fact loaders and builders (tests, incidents, profile), imported lazily | `src/utils/entity/hover-card/hoverCard.facts.ts` |
| Fetching and caching | `src/hooks/entity/useEntityHoverCard.ts` |
| Where View more leads | `src/utils/entity/hover-card/hoverCardViewMore.utils.ts` |
| The card's slots | `src/components/Entity/EntityHoverCardBody/EntityHoverCardBody.tsx` |
| The trigger and overlay (unchanged props) | `src/components/common/PopOverCard/EntityPopOverCard.tsx` |
| Cache lifetimes | ADR:2026-12-03-hover-card-data-lives-in-react-query |
| The registration contract | ADR:2026-12-04-hover-card-types-register-through-get-hover-card-config |
| Surface and slot limits | ADR:2026-11-06-floating-overlays-sit-on-bg-floating (v2) |

## A config

```ts
const TOPIC_HOVER_CARD_CONFIG: HoverCardConfig<Topic> = {
  fields: 'owners,tags,domains',          // what the GET-by-FQN asks for
  toCard: (topic, fqn, t) => ({ ... }),   // entity → HoverCardView (data, no JSX)
  liveFacts: [                            // optional: facts that need another request
    {
      id: 'lag',
      pills: (t) => [{ id: 'lag', label: t('label.lag') }],  // skeletons while loading, "--" on failure
      load: (topic, fqn, t) => getTopicLag(fqn).then((lag) => ({ pills: [...] })),
    },
  ],
};
```

- `toCard` returns data (`HoverCardView`); the card component draws it, so configs stay free of
  React and are unit-tested as plain functions.
- View more uses `getEntityLink(entityType, fqn)`; set `viewMoreHref(fqn, entity)` when the page is
  somewhere else (a column opens its table's schema tab), or return `undefined` for none. The
  entity is passed once it has loaded, for a link that depends on it (an alert's page depends on
  its type, a table's test suite opens the table).
- Set `fetch` only when `entityUtilClassBase.getEntityByFqn` has no handler for the type (a column
  uses `/columns/name/{fqn}`).
- The family colour (wash and icon tile) is not in the config: add the type to
  `HOVER_CARD_FAMILY_BY_TYPE`, which the card reads before the config has loaded.
- A data asset builds its view with `getDataAssetHoverCardView` (header, Tier pill first, the Owner
  row that data assets always show), passing its own pills and any `leadingRows` / `trailingRows`.
- Row kinds: `people`, `tags`, `domains`, `metrics` (MetricTag chips), `refs` (plain name chips,
  such as a user's teams and roles) and `text` (one value, such as
  a storage path; `getTextRows` omits it when there is no value). `badges` with `visualText` draw an
  endpoint's method and path; `code` draws a one-line preview such as a query's SQL.
  `visualTags` draws tag chips in the same slot, such as a tag card's own chip in its colour.
- Governance types are not data assets: their cards (`getGovernanceHoverCardView`) show no Owner
  row unless the type lists one, and hide an empty people row. People cards build on the same view.
- `avatarName` (a user's login) draws their avatar in place of the icon tile, and `titleBadge`
  sits beside the title, such as "Admin".
- `UserPopOverCard` renders the user and team cards through `useEntityHoverCard`, so an owner chip
  and an entity link show the same card. Its title links to the profile and keeps the `user-name`
  and `team-name` test ids. The title stays empty until the user loads, so the login never
  stands in for the display name; when the user cannot be read, it shows the login. A click on
  the title stops there, so a clickable row around the owner chip does not act on it too.
- A user, team, role, persona or bot FQN is its name alone, and the header never splits it at a
  dot: the owner popover opens the card by a raw login such as `john.doe`.
- `iconSrc` puts a logo in the icon tile in place of the type glyph (a service's connector logo
  from `serviceUtilClassBase.getServiceLogo`); the glyph stays the fallback if the image fails.
- A count of children is a live fact reading the list endpoint's `paging.total`, never a `fields`
  array that would list every child: schemas and tables ask with `limit=0`; a service's pipeline
  count comes from the same request as its last run (see the cache record's v2 amendment). A
  count the entity carries (`termCount`, `usageCount`) is asked for in `fields`; a domain's
  sub-domains and a domain's or data product's assets are counted by search, as on their pages
  (v3 amendment). The one exception is an ontology concept's hierarchy: its API has no count
  endpoint, so the card lists `superClasses`/`subClasses`, and re-fetches without them when the
  server refuses a hierarchy past its 10,000-axiom cap. People counts are in the v4 amendment.
- Quality cards (`getQualityHoverCardView`) set `tintByStatus`: an error, warning or success status
  tints the header through `ContextCard.Tone`, as on the quality board (a failed test red, a suite
  with failures amber). `progress` draws a bar in the visual slot, such as a suite's pass rate, or a
  ring (`shape: 'circle'`), such as a KPI against its target. An incident is opened by its
  `stateId` (its header reads "Incident" until it loads), and a test definition has no View more (it
  has no page). A Data Insights chart (`dataInsightCustomChart`) is built from its name alone, with
  no request: a system chart is badged "Data Insights", any other "Custom" (ADR v5 amendment). A
  markdown link to a type with no page keeps its hover card but does not navigate.
- AI and app cards build on the governance view. An LLM model's status is its governance status;
  an MCP server's and an AI application's is their development stage; a task's is its status, with
  a badge for a Critical or High priority and a red Due pill once an open task is overdue. An app's
  status is its last run, a live fact (ADR v6 amendment), and `appName` puts the app's own icon in
  the tile. The AI types, memory, announcement and learning resource have no page in OpenMetadata:
  `getRoutedViewMoreHref` gives no View more, and a markdown link to one keeps its card but does
  not navigate, until a downstream build routes the type through `hasEntityLink`. A task opens its
  asset's Tasks tab.
- `entityUtilClassBase.isPagelessEntityType` decides which markdown links keep their card but do not
  navigate. A downstream build with pageless types of its own adds them by overriding it, and lists
  them in `getEntityTypes` so their links are parsed at all.
- Shared helpers in `hoverCard.utils.ts`: `toPill` and `getMappedStatus` (a type's status map,
  `Record<Value, StatusPresentation>`, to the card's status).
- Pass a timestamp as a `Date` pill value; the card shows it like the status time. A count of an
  array the request asked for is shown even when it is 0; a missing value hides the pill.
- The card applies the slot limits itself (4 pills, 2 rows, 2 chips then `+N`), so list rows in
  priority order and let the card cut.

- **Tier** is stored as a `Tier.*` classification tag; the card shows it as a "Tier" pill and
  leaves it out of the Tags row, so it never takes a chip slot. The pill names its tag
  (`linksTo`), so its value links to the tag page.
- **Links.** What a card names links to its page: tag and glossary term chips, domain and metric
  chips, `refs` chips (teams, roles, a persona), the owners, and a pill with `linksTo`. Configs only
  say what an item names (a `TagLabel`, an `EntityReference`, `linksTo: { type, fqn }`);
  `EntityHoverCardDetails` turns that into an `href` with `getEntityPageHref`, which gives none for
  a type with no page. Plain facts stay static (a data type, a constraint, a method, counts,
  dates, status, path, title), as does a `visualTags` chip, the card's own subject. A deleted
  entity's card links nothing, and a no-access card has no rows. Owners link to their profile but
  open no owner hover card (`Owner interactive="links"`), so no second card opens over this one;
  pressing a link closes the card. Tab from the trigger enters the card's links, Tab past the last
  one leaves it, Shift+Tab from the first returns to the trigger and Escape closes it
  (ADR:2026-12-11-the-entity-hover-card-links-what-it-names).
- A live fact can return a `strip` (`{ tone, label }`); the card shows it below the card on a tinted
  frame. The Table config uses it for the most severe open incident on the table's test cases.

A type with no config still gets the **minimal card**: name, type and path, then the description,
owners and tags the entity carries. It is never blank.

## Registering a type

Add the config to `HOVER_CARD_CONFIGS` in `hoverCard.configs.ts`. That module is loaded with
`import()` the first time a session opens a card, so no route carries the configs; keep helpers
that only a live fact needs behind that fact's own `import()` (see `hoverCard.facts.ts`).

**Collate** registers its own types by overriding `getHoverCardConfig` and `getHoverCardFamily` in
`collate-ui/.../overrides/EntityUtilClassCollate.ts`, falling back to the base class:

```ts
public async getHoverCardConfig(entityType: string) {
  const { COLLATE_HOVER_CARD_CONFIGS } = await import('./collateHoverCard.configs');

  return COLLATE_HOVER_CARD_CONFIGS[entityType] ?? super.getHoverCardConfig(entityType);
}

public getHoverCardFamily(entityType: string) {
  return COLLATE_HOVER_CARD_FAMILIES[entityType] ?? super.getHoverCardFamily(entityType);
}
```
