# A Custom Properties widget's heading is the optional `config.title` on its layout item

- **Status:** Accepted
- **Revisions:** v1 2026-12-15 (initial)
- **Deciders:** OpenMetadata UI maintainers
- **Guard:** `CustomPropertiesWidget.utils.test.ts` (title parsing) and `CustomPropertiesRightPanel.test.tsx` (heading fallback)
- **Related:** #39637, #40617

## Context
Every Custom Properties widget added through Customize UI was headed "Custom Properties", so two
such widgets on one tab, or a widget holding a chosen subset, could not say what they held.
Persona layouts already keep per-widget settings in the free-form `config` object of each layout
item; `page.json` and `tab.json` type `layout` as an untyped object, so the server stores whatever
the UI writes there.

## Decision
- A Custom Properties widget's heading is the optional string `config.title` on its layout item,
  next to its other settings (`displayMode`, `propertyNames`, `size`, `propertyLayout`).
- The UI trims it on read. A missing, non-string, blank or whitespace-only value means the default
  heading "Custom Properties".
- The Customize UI editor caps the title at 64 characters
  (`CUSTOM_PROPERTIES_WIDGET_TITLE_MAX_LENGTH`): long enough for a descriptive name, short enough to
  fit a side-panel widget header. The cap is enforced only by the editor's input, not on read, so a
  longer value written by another client renders truncated by the widget header.
- No JSON Schema field, migration or server validation backs it.

## Consequences
- Other writers of persona layout documents (Collate, API clients) set a custom heading by writing
  `config.title`, and must expect the UI to ignore non-string values.
- Layouts saved before this record have no title and keep the default heading.
- Making the title a typed schema field, or validating its length on the server, would need a new
  record and a migration of existing layouts.
