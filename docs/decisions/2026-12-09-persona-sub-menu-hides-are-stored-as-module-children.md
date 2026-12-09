# A persona's AI-mode sub-menu hides are stored as children of their module

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** Harshit Shah
- **Guard:** `sidebarCustomization.test.ts` (`getHiddenSubNavItemIds`, `filterSubNavConfig`,
  `applySubNavEntryPaths`) and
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

Separately, `SubNavItem.adminOnly` hides a sub-item from non-admins. Use it when the target route
is wrapped in `AdminProtectedRoute`, so the menu never offers a page the user cannot open.

## Consequences
When a module's default sub-item is hidden (Glossary for Governance), the module's main entry opens
its first visible sub-item instead (`applySubNavEntryPaths`). Persona hides are navigation, not
access control: a hidden page stays reachable by URL, and access is governed by policies and the
route's own guard.
Collate modules that define their own sub-menu get persona hiding through the shared sidebar, but
must set `adminOnly` on their own admin-only items.
