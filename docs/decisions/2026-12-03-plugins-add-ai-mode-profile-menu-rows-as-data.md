# Plugins add AI-mode profile menu rows as data, and the menu draws them

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial)
- **Deciders:** UI
- **Guard:** `AIUserMenu.browser.test.tsx` (real react-aria menu: Arrow Down from "My Data & Following" lands on the contributed row, Enter runs its action)
- **Related:** open-metadata/openmetadata-collate#9233

## Context
Collate needs a "Connect your AI tools" row in the AI-mode profile menu, directly below
"My Data & Following". OSS core must not import plugin code, and the menu had no slot. A slot that
renders a plugin component would let each plugin restyle its row, and react-aria builds menu
collections from its own item elements, so arbitrary wrapper components are fragile there.

## Decision
The `app-mode.userMenu.items` extension point takes `AppModeUserMenuItemContribution` data:
`key`, an i18n `label`, an `icon` and `onAction(navigate)`. `AIUserMenu` renders each contribution
as its own row, after "My Data & Following", in registration order, with the test id
`ai-user-menu-<key>`. The action receives the router's `navigate`, so a row that opens a modal does
it by changing the URL; the plugin owns the overlay that reads the URL.

## Consequences
Contributed rows always match the built-in rows and need no styling of their own. A row cannot
render custom content (a value, a submenu); adding that means extending this contract, not
contributing a component. Collate's `?modal=connect-ai-tools` overlay is the first consumer.
