# Context Center comes directly after Connections in the AI-mode sidebar

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** Product (2.2 release), UI maintainers
- **Guard:** `SidebarSubMenuVisibility.browser.test.tsx` › *a persona with no saved sidebar shows the default items in order* (OSS);
  `AppModeSidebarPersonaCustomization.spec.ts` (`COLLATE_APP_MODE_SIDEBAR_DEFAULT_VISIBLE_NAV_KEYS`, Collate nightly)
- **Related:** ADR:2026-12-21-context-center-stays-in-collates-visible-ai-mode-sidebar (superseded)

## Context
Context Center is a major part of the 2.2 release, and product wants it right after Connections
in the menu. It sat at `navOrder` 80, the last of the 10 visible items in Collate. Any new module
below 80 pushed it under **More** in Collate only, and OSS CI could not catch that. The superseded
record kept it visible by asking every new module to sort above 80.

## Decision
`contextCenterModule.navOrder` is 25: after Connections (20) and before Collate's Governance (30)
and Observability (40). The default order is:

- OSS: Home, Explore, Connections, Context Center, Observability, Govern, Marketplace, AI Registry,
  Lineage.
- Collate (visible 10): New Chat, Home, Explore, Connections, Context Center, Governance,
  Observability, Dashboards, Automations, Marketplace.

A module that must sit between Connections and Context Center needs product sign-off.

## Consequences
Context Center no longer sits on the overflow boundary, so a new module cannot push it under More.
Marketplace (70) is now the last visible item in Collate, and a new module sorting below 70 pushes it
under More instead. Personas that already saved a sidebar layout keep their saved order; only the
default changes. The Classic sidebar has no Connections item and is unchanged.
