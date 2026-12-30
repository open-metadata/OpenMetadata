# Theme and sidebar-collapse preferences are per device, in localStorage

- **Status:** Accepted
- **Revisions:** v1 2026-10-09 (initial) · v2 2026-10-28 (compact also rails the submenu) · v3 2026-12-07 (Compact Sidebar removed; dual-nav rule restored)
- **Deciders:** Chirag Madlani
- **Guard:** `theme-boot.test.ts` (the `index.html` boot script reads all three `ui-theme` values);
  `theme-provider.test.tsx` (`system` follows `prefers-color-scheme` live);
  `useSidebarState.test.ts` (a top-level main-nav toggle persists; the submenu always opens expanded);
  `Sidebar.transitions.test.tsx` (a top-level collapse survives a remount; entering a sub-context rails main and opens the submenu)
- **Related:** #35008, #35009, #33504, #36482, openmetadata-collate#9360

## Context
The Preferences page (Account) adds Theme (Light / Dark / System), Compact Sidebar and Language.
None of these has a backend field, and the theme must be applied before the bundle loads, or
the page flashes the wrong theme.

## Decision
- `localStorage['ui-theme']` is `light | dark | system`. Anything else is treated as unset, and
  the default is **light**. `system` resolves through `matchMedia('(prefers-color-scheme: dark)')`
  and follows OS changes while it is selected.
- Two readers must agree on those values: the `#theme-restore` boot script in `index.html` and
  `getStoredTheme`/`resolveTheme` in `theme-provider.utils.ts`. A new value goes into both, in
  the same PR.
- `localStorage['aiShell.sidebar.mainCollapsed']` (`'true'`/`'false'`) is the saved top-level
  main-nav collapse. Only the sidebar's own main-nav collapse button writes it, and only at the top
  level (see v3). The key lives in `appModeSidebar.constants.ts`.
- Language reuses the user menu's flow: load the locale, change the language, then reload.

## Consequences
No migration and no API change. Preferences do not roam, so a user sets them on each browser.
Moving them to the user profile would mean a backend field and a new record that supersedes
this one. The boot script cannot import TypeScript, so the duplicated value list is the price
of a flash-free first paint.

## Amendment

v2, 2026-10-28: compact means every nav panel shows as its icon rail. Inside a sub-context the main
nav is always railed, so the preference now decides how the submenu opens: railed when compact,
expanded otherwise. It applies on entering a sub-context and straight away when changed from
Preferences, which also drops any transient main-nav expand so only one full panel is ever open.
Only the Preferences toggle writes the preference. The sidebar's own collapse/expand buttons, for the
main nav at the top level and for the submenu, are transient: they never change Compact Sidebar, and
they reset to it on a sub-context change or reload.

v3, 2026-12-07: supersedes v2. The Compact Sidebar toggle is removed from Preferences, along with
`setCompactSidebarPreference` and the `aiShell.sidebar.mainCollapsedChange` event. Dual navigation
follows one rule, "expand where I am, collapse where I came from" (as in #33504):
- At the top level, the main-nav collapse button writes `aiShell.sidebar.mainCollapsed`, so the state
  survives module switches and reloads.
- Inside a module with a submenu, the main nav is always the icon rail. An expand there is transient.
- The submenu always opens expanded. A collapse is transient.
- Transient state resets on a sub-context change or a reload, and only one full panel is open at a time.
