# Articles are archived before they are deleted for good

- **Status:** Accepted
- **Revisions:** v1 2026-12-25 (initial) · v2 2026-12-25 (every way to restore; extraction resumes)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `KnowledgePageArchiveIT`, `ContextMemoryExtractionRequestIT`
- **Related:** ADR:2026-12-24-article-text-is-drafted-and-reviewed-beside-the-article

## Context
Deleting an article removed it and everything under it at once. The Context Center design moves it to the
archive instead, where it can be restored or deleted for good, as documents already can. Pages had no
`deleted` property, and callers of the API and SDK rely on a delete being permanent.

## Decision
- **Pages can be soft-deleted**: `page.json` has `deleted`, and archiving or restoring an article does the
  same to the pages under it.
- **The page endpoints keep `hardDelete=true` as their default**, unlike other entities. A caller that says
  nothing still deletes for good; the AI-mode article page sends `hardDelete=false`.
- **Quick links are archived like articles** from the AI-mode list. **Folders are still deleted for good**,
  since a folder can only be deleted while it is empty.
- **An archived article holds nothing new**: creating an article in it, moving one into it, and restoring
  a single sub-article while it stays archived are refused, because no list or menu would show the result.
- **An archived article is left out of lists, search, counts and what agents read** unless the caller asks
  for deleted pages.

## Consequences
A caller that already sent `hardDelete=false` now archives. The 2.2.0 migration gives stored pages
`deleted: false`, because MySQL's generated column is null without it and lists filter on that column.

## Amendment (v2, 2026-12-25)
- **A `PUT` of an archived sub-article is a restore**, so it is refused too while the article above it stays
  archived.
- **Restoring an article queues the extraction it was waiting for**, which archiving had cancelled.
- **The page offers Restore and Undo to people with `EditAll`**, which the server asks for, not to everyone
  who may delete.
