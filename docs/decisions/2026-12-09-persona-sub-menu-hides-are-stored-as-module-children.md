# A persona's AI-mode sub-menu hides are stored as children of their module

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** Harshit Shah
- **Guard:** `sidebarCustomization.test.ts` (`getHiddenSubNavItemIds`, `filterSubNavConfig`,
  `applySubNavVisibility`) and
  `CustomizeAppModeSidebarPage.utils.test.ts` (`sub-nav items`)
- **Related:** Slack report: AI-mode persona cannot hide Workflows but keep Glossary under Governance

## Context
The AI-mode sidebar persona customization (`askCollateSidebar` in the persona doc-store document)
covered only top-level modules and the "More" group. Items inside a module's sub-menu (Governance →
Glossary, Workflows, …) came from the module config and could not be hidden per persona, while
Classic mode could. Sub-item keys repeat across modules, so a bare key cannot identify one.

## Decision
A module with a sub-menu stores its sub-items as `children` of its own `NavigationItem`, wherever the
module sits (top level or under "More"). A sub-item's id is `<subNavKey>.<itemKey>`
(`getSubNavItemId`). The sidebar drops a sub-item whose stored entry has `isHidden: true`; a
sub-item missing from the stored list stays visible, so items added to a module later appear
without a re-save. Sub-items keep the order their module defines; the editor offers visibility
toggles for them, not drag and drop.

Every save writes the sub-item children of every module that has a sub-menu, hidden or not, so the
stored list mirrors what the editor showed.

## Consequences
When a module's default sub-item is hidden (Glossary for Governance), the module's main entry opens
its first visible sub-item instead. When every sub-item is hidden, the module leaves the main nav,
as if the module itself were hidden, rather than opening a hidden page beside an empty sub-menu
(`applySubNavVisibility`). A sub-menu section left with no items loses its header too, whether a
persona hide (`filterSubNavConfig`) or a missing permission (`SubPanel`) emptied it.
Renaming a sub-item's key drops its stored hide: the old id matches nothing, so the item shows
again for that persona until an admin hides it again. Treat sub-item keys as stable. Persona hides are navigation, not
access control: a hidden page stays reachable by URL, and access is governed by policies and the
route's own guard.
Collate modules that define their own sub-menu get persona hiding through the shared sidebar.
Hiding Workflows from users who cannot use it is left to the planned permission-based Workflows
access, not to an admin-only flag on the menu item.
