# Search-backed entity lists and Data Quality reports apply the domain-only scope

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial)
- **Deciders:** Anuj Kumar Yadav
- **Guard:** `DomainIsolationIT.test_domainOnlyUser_dataQualitySummaryAndListTotalStayInScope`
- **Related:** #39668, #33835, EPIC #33833,
  ADR:2026-10-30-a-domain-only-users-all-domains-covers-only-their-domains

## Context
ADR:2026-10-30-a-domain-only-users-all-domains-covers-only-their-domains leaves search to apply
`DomainOnlyAccessRole` only when search access control (`enableAccessControl`) is on, which is off
by default. Two reads that are not free-text search were caught by that rule:

- **Search-backed entity lists** (`EntityResource.listInternalFromSearch`: test cases, context
  memories, knowledge pages) already drop the rows a domain-only user may not read, one by one. With
  the scope left out of the query, `paging.total` still counted those rows, so the list could say
  "Total: 6" while showing 4.
- **The Data Quality report** (`/dataQualityReport` and `/batch`) returns only counts, so nothing
  checked any row: on "All Domains" the dashboard counted every domain's test cases, results and
  incidents.

## Decision
- Search-backed entity lists and the Data Quality report apply the `DomainOnlyAccessRole` scope (the
  user's domains, their sub-domains, and items with no domain, as entity-level `hasDomain()` allows)
  whatever `enableAccessControl` says. The scope comes from `EntityUtil.domainAccessScopeFilter`.
  It changes nothing for admins, bots, or users without the role.
- Everything else under search keeps the earlier rule: global search (`/search/query`), Explore and
  search aggregations apply the role only with search access control on.

## Consequences
A domain-only user's list totals and Data Quality counts match the rows they can open. For the
lists this only moves the existing per-row decision into the query; for the report it adds a filter
that was missing. Explore still shows other domains' assets to such a user with search access
control off, as the earlier record states. Extending the scope to global search would revisit that
record's decision, not this one.
