# Unindexed settings lists search by name through `/<entity>/search` and page by offset while searching

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial)
- **Deciders:** OpenMetadata UI maintainers
- **Guard:** `PolicyResourceIT#test_searchPoliciesEndpoint`, `RoleResourceIT#test_searchRolesEndpoint`, and the
  "roles/policies pagination and search" suites in `AccessControlSettings.browser.test.tsx`
- **Related:** open-metadata/openmetadata-collate#9802

## Context
Roles and policies have no search index, so the AI-mode Access Control lists cannot use `searchQuery`.
Their list endpoints page by cursor and take no name filter. `GET /v1/roles/search` already did a name
search through `EntityResource.searchInternal`; policies had nothing.

## Decision
- An entity without a search index is searched through `GET /v1/<entity>/search?q&fields&limit&offset&include`.
  The endpoint delegates to `EntityResource.searchInternal`, which does a case-insensitive substring match on
  `name` or `displayName`, applies the usual authorization, and pages by `limit`/`offset`, returning
  `paging.total`. `GET /v1/policies/search` follows `GET /v1/roles/search`.
- A settings list built on these endpoints uses cursor paging while the search box is empty and offset paging
  (`offset = (page - 1) * pageSize`) while a term is active.
- The term lives in the settings hash as `search`, next to `page`/`cursor`/`pageSize`, so a reload restores both
  the term and the page. A new search, a page-size change, and a delete all go back to page 1 and keep the term.

## Consequences
- A search is a SQL `LIKE` on the entity table, which is fine for small tables such as roles and policies.
  A large or frequently searched entity should get a search index instead.
- Clients must not mix the two paging modes: a cursor from the list endpoint means nothing to `/search`,
  and an offset means nothing to the list endpoint.
- Revisit this if roles or policies gain a search index; the lists would then move to `searchQuery`.
