# The AI Registry list URL carries its sort and repeated multi-value filters

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** OpenMetadata UI maintainers
- **Guard:** `RegistryBrowse.utils.test.ts`, `AIRegistryPage.browser.test.tsx`
- **Related:** #41349

## Context
The `/ai-registry` list keeps its state in the URL so a filtered view can be shared and survives a
reload. The redesign added a sort control and made the type and status filters multi-select, so the
URL shape became a contract that links, bookmarks and tests depend on.

## Decision
- The list defaults to `updatedAt` descending. `?sort=name` (displayName ascending) is the only
  alternative; any other value falls back to the default. Changing the sort keeps the current page.
- `type`, `status`, `domain` and `product` take several values as repeated parameters
  (`?status=Draft&status=Approved`). Values of one key are OR-ed (`terms`); different keys are AND-ed.
- `type=agent` selects AI Applications whose `applicationType` is Agent; `type=aiApplication`
  without `agent` selects the other AI Applications.
- Changing a filter or the search text resets `page`; changing `view` or `sort` does not.

## Consequences
Old single-value links keep working, since one value is a repeated parameter of length one. Adding
another sort means adding a value here, not a free-form `sortField` parameter.
