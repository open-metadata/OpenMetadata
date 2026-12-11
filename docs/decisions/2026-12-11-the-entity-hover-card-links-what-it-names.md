# The entity hover card links what it names, and nothing in it opens another overlay

- **Status:** Accepted
- **Revisions:** v1 2026-12-11 (initial)
- **Deciders:** design review (open-metadata/openmetadata-collate#9359)
- **Guard:** `context-card.test.tsx` ("ContextCard is static"), `hover-card.test.tsx` ("keyboard path through the card"), `owner.test.tsx`, `EntityHoverCardDetails.test.tsx`, `EntityPopOverCard.browser.test.tsx`, `playwright/e2e/Features/HoverCardLinks.spec.ts`
- **Related:** open-metadata/openmetadata-collate#9359, ADR:2026-11-06-floating-overlays-sit-on-bg-floating (v2 made the card a static preview), ADR:2026-12-04-hover-card-types-register-through-get-hover-card-config

## Context

The entity hover card was a static preview: every descendant took `pointer-events: none` except
View more and the pager. A user who saw a table's tag, domain or owner in the card had to open the
table and find the chip again to reach it. The preview rule existed to stop a second overlay (an
owner hover card, a tooltip) opening over the card, not to stop navigation.

## Decision

- `ContextCard` exempts `a[href]` from its pointer rule, beside `[data-card-control]`. Everything
  else inside the card (tooltips, buttons, a registered hover card) stays inert.
- The people row renders `Owner interactive="links"`: profile links, but no owner hover card and a
  static `+N` count. A people row with `isStatic` links nothing. `ContextCardPill.href` links a
  pill's value.
- Configs stay free of React and routes: they say what an item names (a `TagLabel`, an
  `EntityReference`, a pill's `linksTo`). `EntityHoverCardDetails` builds each `href` with
  `getEntityPageHref`, which gives none for a type without a page (`hasEntityLink`).
- Linked: tag and glossary term chips, domain and metric chips, `refs` chips, owners and the Tier
  pill. Static: data type, constraint and method badges, counts, sizes, dates, schedule, status,
  path, title, and a `visualTags` chip (the card's own subject). A deleted entity's card links
  nothing.
- `HoverCard isTabbableContent`, which `ContextHoverCard` sets and other hover cards leave off:
  Tab from the trigger enters the card (it renders in a portal at the end of the page); Tab past
  its last control moves to the control after the trigger; Shift+Tab from its first control returns
  to the trigger; Escape returns focus to the trigger. In every hover card, pressing a link closes
  it. A linked badge or tag chip shows the focus ring on keyboard focus.

## Consequences

A card can take the user one step further without a second card ever opening over it. The card
opens 300 ms after its trigger takes focus, so a keyboard user who pauses on a trigger Tabs through
the card's links before the next trigger, and one who Tabs on at once skips the card; in a table
of assets that adds Tab stops only where the user stops to read. A new row
kind that names an entity must pass its target through `EntityHoverCardDetails` to get a link; one
that does not stays static by default. A control that is not a link (a button, a toggle) still has
to carry `data-card-control` and be added deliberately. Revisit if the card must offer an action
that opens another overlay, which this rule forbids.
