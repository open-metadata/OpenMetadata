---
name: write-stories
description: Use when you create or change a component in `openmetadata-ui-core-components`. Gives the rules for writing its Storybook stories: which states get a story, imports, play functions and mocks.
---

# write-stories

Every core component you create or change gets stories, and a JSDoc on the component that says what it is, when to use it and when not, and its typography.

Run every command from `openmetadata-ui-core-components/src/main/resources/ui`, where Storybook 11 is installed:

```bash
cd openmetadata-ui-core-components/src/main/resources/ui
npx --no-install storybook skills write-stories
```

Follow that command's output: it lists the Storybook commands for this step and when to use them.
Run those with `npx --no-install` too. If it fails, Storybook is not installed here: run `yarn install`
in the package first, never a bare `npx storybook`, which would fetch an unpinned version.
The instructions ship with the installed `storybook` package, so they match its version.

For the design rules the components follow, read the guide pages the same commands list:
Guides / Start here, Guides / AI mode page patterns, Foundations / Typography rules.
