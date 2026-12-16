# Incident groups count only the incidents a domain-only caller may read

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `IncidentGroupsIT.testDomainOnlyUserGroupsOnlyIncidentsItMayRead`,
  `IncidentGroupsIT.testDomainOnlyUserGroupsFollowTheTestedTablesDomain`,
  `DataQualityTimeSeriesDomainScopeIT.incidentGroupsCountOnlyIncidentsTheMemberMayRead`,
  `ListFilterTest.incidentAccessScopeFollowsTheTestedTablesDomain`,
  `DomainAccessFilterTest.testShouldApplyToBots`
- **Related:** #40786, #38979,
  ADR:2026-10-30-a-domain-only-users-all-domains-covers-only-their-domains,
  ADR:2026-11-13-a-listing-filters-its-rows-in-sql-compiled-from-the-callers-policies

## Context
`GET /v1/dataQuality/testCases/testCaseIncidentStatus/incidentGroups` counts incidents in SQL. It
is authorized once, on no test case unless `testCaseFQN` is passed, and `hasDomain()` allows a
request with no resource. A user with `DomainOnlyAccessRole` therefore saw other domains' tables as
groups, and their incidents in every count, trend and related-entity list. The flat incident
listing checks each row (#38979), but an aggregate cannot be corrected row by row after it is
counted. The list-scope pushdown declares no test case storage and is off by default, so it cannot
scope these queries yet.

## Decision
- For a caller that is not an admin and holds `DomainOnlyAccessRole`, directly or through a team,
  the group queries keep an incident only when its test case's table is in one of the caller's
  domains or their sub-domains, or in no domain. A caller with the role and no domains sees only
  incidents on tables in no domain.
- The table's domain is its own, or the one it inherits from its schema, database or service; the
  nearest level with a domain decides, as for the `domain` filter.
- A domain set on the test case itself does not count. An incident is authorized against
  `TestCaseResourceContext`, which resolves the test case's entity link to its table, so the SQL
  reads the same domain the authorizer does.
- Who is scoped is `DomainAccessFilter.shouldApply`, so bots that hold the role are scoped too,
  unlike `EntityUtil.addDomainQueryParam`: the item read and the row-checked drill-down do not
  exempt them.
- The scope is a filter parameter, so the group page, its related tables and test definitions,
  its trend and the group count are all scoped. The `domain` parameter still narrows within it.

## Consequences
For a domain-only caller, a group counts what its drill-down lists. Restrictions that come from
other policies, such as owner or tag conditions or a custom role that uses `hasDomain()` under
another name, still reach the drill-down but not the counts. Applying the caller's compiled list
scope instead needs test cases in the list-scope pushdown. The scope adds EXISTS checks on the
table's four domain levels to each incident row, and only for domain-only callers.
