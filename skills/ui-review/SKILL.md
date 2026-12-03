---
name: ui-review
description: Use when asked to review, see or be shown core components, stories or their states, or after a visible change to a core component. Creates a Storybook review page that shows them rendered.
---

# ui-review

Use it to show the user the components a change affects.

Run every command from `openmetadata-ui-core-components/src/main/resources/ui`, where Storybook 11 is installed:

```bash
cd openmetadata-ui-core-components/src/main/resources/ui
npx --no-install storybook skills ui-review
```

Follow that command's output: it lists the Storybook commands for this step and when to use them.
Run those with `npx --no-install` too. If it fails, Storybook is not installed here: run `yarn install`
in the package first, never a bare `npx storybook`, which would fetch an unpinned version.
The instructions ship with the installed `storybook` package, so they match its version.

For the design rules the components follow, read the guide pages the same commands list:
Guides / Start here, Guides / AI mode page patterns, Foundations / Typography rules.
