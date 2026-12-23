# Lineage authorizes up to 10,000 nodes per request

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial)
- **Deciders:** Vishnu Jain
- **Guard:** reviewer for the value; `LineagePermissionFilterTest.graphOverTheCeilingHidesTheRemainderRatherThanReturningIt`
  for failing closed past it; `SubjectContextTest.testOwnerTeamPoliciesLoadOncePerBulkCheck` for the sharing
- **Related:** open-metadata/OpenMetadata#32437, open-metadata/OpenMetadata#34375

## Context
`LineagePermissionFilter` checks every node of a lineage graph for a non-admin and removes, unchecked,
every node past its ceiling. The ceiling was 500, picked without a measurement. Busy assets pass it at
depth 1, so `get_entity_lineage` returned a partial graph even with cursor paging.

Measured on a local server, non-admin, depth 1, tables owned by 30 teams: checks cost about 4.3 ms per
node, because each team-owned node reloaded its owning team's hierarchy and policies, twice per check.
500 nodes took 2.2 s. Loading each owning team once per bulk check (`SubjectCache.withOwnerTeamPoliciesShared`)
brought 500 nodes to 0.5 s and 6,000 nodes to 2.1 s: about 0.27 ms per node plus a few ms per distinct
owning team.

## Decision
The ceiling is 10,000 nodes. Owner-team policies are shared only within one bulk check and never
across requests, so a policy edit takes effect exactly as it did before.

## Consequences
Real assets at depth 3 are fully authorized; the worst case is about 3 s per call. The ceiling stays
because graph size is otherwise unbounded (depth 10 on a hub can reach tens of thousands of nodes) and
each page of a paged call re-checks the whole graph. Past the ceiling the filter still fails closed.
Admins are not filtered. The search lineage path (`SearchLineagePermissionFilter`, 1,000 references)
keeps its own ceiling: it gains the same sharing, but was not measured here. Revisit if per-node
cost drops further (for example a per-type decision when no deny rule can apply) or if paging moves
authorization to the page.
