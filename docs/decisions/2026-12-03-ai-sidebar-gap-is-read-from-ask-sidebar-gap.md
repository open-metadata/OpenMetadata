# The AI-mode sidebar's section gap is read from --ask-sidebar-gap, 14px by default

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial)
- **Deciders:** Rohit0301
- **Guard:** reviewer
- **Related:** open-metadata/openmetadata-collate#9150, #39676, open-metadata/openmetadata-collate#9247

## Context
OpenMetadata and Collate share the AI-mode sidebar (`components/platform/ai-shell/Sidebar`). OpenMetadata
has a short nav and no recent region, so its sections read best 14px apart. Collate adds more nav items
plus its recent chats and needs 10px to fit. The OSS UI has no product flag, and inferring the
distribution from which slots are contributed would tie spacing to an unrelated extension point.

## Decision
`.ask-main-panel` and the collapsed `.ask-rail` take their `gap` from
`var(--ask-sidebar-gap, calc(var(--tw-spacing) * 3.5))`. OpenMetadata never sets the property.
A distribution sets it in its own theme: Collate sets `calc(var(--tw-spacing) * 2.5)` on
`.assistant-layout` in `collate-ui/.../styles/ai-mode-theme.css`. The Collate change ships with or
before any OSS change that renames or removes the property.

## Consequences
Each distribution owns its density without OSS knowing which one it runs in. Renaming the property is a
cross-repo change: rename it in Collate's theme first, or Collate falls back to 14px. A new value
for OpenMetadata changes only the fallback here.
