# A persona's AI sidebar may pin a module's sub-menu items to the top level

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** UI team
- **Guard:** `useCustomizedMainNav.test.ts`, `sidebarCustomization.test.ts`, `PrebuiltPersonaLayoutSeedTest`
- **Related:** ADR:2026-12-09-persona-sub-menu-hides-are-stored-as-module-children, the seeded `MarketplaceConsumer` persona

## Context
The Data Marketplace persona needs a flat sidebar (Home, Domains, Data products, Data access
requests). Those entries are sub-menu items of the `marketplace` module, not modules, and the
stored `askCollateSidebar` list only knew module ids. A flat layout could not be expressed without
adding modules that duplicate existing routes.

## Decision
A top-level entry in a persona's `askCollateSidebar` list, or a child of its `more` entry, may be a
sub-menu item id, `<subNavKey>.<itemKey>` (for example `marketplace.domains`). It renders as a
top-level item built from that sub-menu item's icon, label and path.

- Pinned items are lookup-only: they are never appended like a new module, and an id that no
  installed module provides is dropped, so a Collate-only item disappears cleanly in OpenMetadata.
- Items that need a permission (`requiredPermission`) cannot be pinned, because the main sidebar
  does not check permissions.
- The pin and the entry in its module's sub-menu share one id and one visibility. The settings
  editors list a pinned item once, at the place it is pinned to.
- When a persona hides a module and pins some of its items, that module's sub-panel does not open.

## Consequences
A persona can ship a task-shaped sidebar without new modules or routes. Every sidebar editor must
keep pinned entries on save. A module that renames a sub-menu item key orphans any pins to it, and
the pin is then dropped silently, like any other unknown id.
