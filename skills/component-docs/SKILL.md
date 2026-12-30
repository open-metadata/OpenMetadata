---
name: component-docs
description: Use before building or changing UI in `openmetadata-ui` or `openmetadata-ui-core-components`, or when asked about a core component's props, API, meaning or usage. Looks the components up in the core-components Storybook (props, story code, when to use them, typography) and its guide pages, so you reuse what exists instead of building a duplicate.
---

# component-docs

Before you edit any UI file, look up every core component the change uses.

Run every command from `openmetadata-ui-core-components/src/main/resources/ui`, where Storybook 11 is installed:

```bash
cd openmetadata-ui-core-components/src/main/resources/ui
npx --no-install storybook skills component-docs
```

Follow that command's output: it lists the Storybook commands for this step and when to use them.
Run those with `npx --no-install` too. If it fails, Storybook is not installed here: run `yarn install`
in the package first, never a bare `npx storybook`, which would fetch an unpinned version.
The instructions ship with the installed `storybook` package, so they match its version.

For the design rules the components follow, read the guide pages the same commands list:
Guides / Start here, Guides / AI mode page patterns, Foundations / Typography rules.
