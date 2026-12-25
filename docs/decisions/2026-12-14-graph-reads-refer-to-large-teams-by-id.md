# Graph reads refer to large teams by id and a member digest

- **Status:** Accepted
- **Revisions:** v1 2026-12-14 (initial) · v2 2026-12-22 (the plan's inexact flag reaches graph
  callers)
- **Deciders:** OpenMetadata maintainers (search, graph and access control)
- **Guard:** `FusekiOwnerInTeamRendererTest`, `FusekiPolicyHeaderSizeTest`,
  `FusekiPolicyAstGoldenTest` (its fixture is parsed and evaluated by the Fuseki extension's
  `OpenMetadataPolicyGoldenTest`), `PolicyPushdownSoundnessTest`, `TeamMemberLoadingTest`,
  `MembershipDigestTest` (the vector is shared with the Fuseki extension's `MembershipDigestTest`),
  `FusekiPolicyAstClientTest`, `RdfEntityScopeMembershipTest`, `RdfTeamMembershipIT`
- **Related:** #40591, open-metadata/jena `openmetadata/owner-in-team`

## Context

A non-admin SPARQL read carries its policy in the `X-OpenMetadata-Policy-Ast` header, and the
Fuseki extension refuses a header over 128 KiB. `matchTeam()` listed the owner id of every live
member of the policy's team subtree, about 78 bytes each, so a team of 1,680 or more members made
the read fail with HTTP 400. Above `MAX_SUBTREE_USERS` (2,000 relationship rows) members were not
listed at all and rows owned by members were hidden.

Fuseki cannot simply resolve membership from its own graph: membership reaches the graph
asynchronously, and a graph that still lists a removed member would grant more than REST, in an
allow and under a `NOT` alike.

## Decision

- Fuseki advertises Policy AST protocol version 2 (`X-OpenMetadata-Policy-Ast: 2` on `OPTIONS`).
  Only against version 2 or higher does OpenMetadata send the leaf
  `{"op":"OWNER_IN_TEAM","teams":[<sorted team ids>],"members":"<digest>"}`; against version 1 the
  header is the same as before. Plans for the two versions are cached under different scopes.
- Version 2 lists members exactly as version 1 while the whole header fits 128 KiB, the limit the
  Fuseki extension enforces (`FusekiPolicyAstRenderer.HEADER_BUDGET_BYTES`). It sends the leaf only
  for a team set whose members cannot be listed: one kept only as a digest, or, while the header is
  over 128 KiB, the largest listed team sets, one at a time, until it fits. A header still over the
  limit after every team set is switched is sent as is, with a warning, and Fuseki refuses it as
  before. For one team under one `matchTeam()` allow, the thresholds are:

  | Live members of the team subtree | Version 1 | Version 2 |
  | --- | --- | --- |
  | up to 1,679 | listed, exact | listed, exact (unchanged) |
  | 1,680 to 2,000 relationship rows | listed, refused with 400 | leaf |
  | 2,001 to 20,000 relationship rows | team ids only, lower bound | leaf |
  | above 20,000 relationship rows | team ids only, lower bound | team ids only, lower bound |

  Where the list appears twice in one policy (deny `!matchTeam()` with an allow of `matchTeam()`)
  the switch comes at about 840 members. The 2,000 and 20,000 caps count relationship rows,
  soft-deleted users included; the digest covers live users only.
- `members` is the lowercase hex SHA-256 of the distinct, lowercased, sorted live member user ids
  joined by `\n` (the empty set digests the empty string). OpenMetadata computes it from the
  team-to-user `has` relationship rows with the same query and cache as before
  (`MAX_DIGEST_USERS = 20,000`), and loads the users of a team set above 2,000 rows only when a
  version 2 Fuseki plan asks for its digest; search and a version 1 Fuseki load none of them, as
  before. Fuseki computes it over the `<team> om:has <user>` edges of the
  knowledge graph and uses the graph's members only when the digests are equal. It reads no other
  shape: a user's `om:memberOf` and a team's `om:hasMember` come from entity snapshots that lag a
  change made through the other entity, and other graphs, such as ontology releases, do not state
  membership.
- The `om:has` edge mirrors the team-to-user relationship rows. In `EntityRepository` the
  single-row `addRelationship` and `deleteRelationship` queue their edge write, and this change makes
  seven bulk methods do the same: `deleteTo`, `deleteFrom`, `bulkAddToRelationship`,
  `bulkRemoveToRelationship`, `updateToRelationships`, and `deleteToMany` and `deleteFromMany`, the
  clears of a CSV import's batch update (`updateManyEntitiesForImport`). The batch update stores
  rows again partly through bulk inserts that queue nothing, so the two clears queue each live row
  they delete as a refresh, which the live writer checks against the database after the commit: a
  row stored again stays in the graph, the others leave it. So a membership changed through a user
  edit, a team edit, `PUT /teams/{id}/users`, `DELETE /teams/{id}/users/{userId}`, a user CSV
  import (one PUT per row) or an import batch update converges in the graph. These four deletes
  read the rows they delete only for a shape the graph mirrors (`RdfUpdater.mirrorsRelationship`).
  Other bulk relationship writes in `EntityRepository` still change the database alone, and their
  edges reach the graph at the next RDF reindex: `updateFromRelationships` (team parents, reviewers,
  data products), the batch `storeOwners`, `storeDomains`, `storeReviewers` and
  `storeDataProducts` (batch create and import batch update) and `bulkInsertRelationships` of the
  repositories' batch stores, the single-entity `storeOwners`, `storeReviewers` and
  `storeDataProducts`, and the bulk owner removal through `bulkRemoveFromRelationship`. None of them
  writes a team-to-user `has` row (users and teams store theirs through `addRelationship`), so the
  member digest does not depend on them. `om:memberOf` and `om:hasMember` are
  replaced on each write of their entity, also when the list became empty.
- On a mismatch Fuseki takes the bound that can only narrow the result: the teams' own rows, or,
  under a `NOT`, every owned row. It warns at most once per team set every five minutes and
  answers with `X-OpenMetadata-Policy-Inexact: 1`. A plan that carries the leaf is marked not exact
  (`PushdownPlan.exact() == false`).
- OpenMetadata probes the protocol version again every five minutes, and at once when Fuseki
  answers a header with the leaf with HTTP 400; if Fuseki no longer advertises 2, that read is sent
  again with the version 1 header. A Fuseki that still advertises 2 and keeps refusing (a header
  still over its limit) is re-probed on a refusal at most every 30 seconds
  (`REFUSAL_REPROBE_INTERVAL`), so a rollback within those 30 seconds is seen at the first refusal
  after them or at the five-minute refresh.

## Consequences

The header no longer grows with team size where version 1 could not list the members, and teams
that version 1 lists are unchanged, exact whatever the graph holds. For a team sent as the leaf,
member-owned rows are hidden while the graph's edges differ from the database, after a membership
change until its live write applies, and on a deployment whose graph predates this change until
an RDF reindex rewrites the edges; no read sees more than REST allows. Neither the inexact flag of
the plan nor Fuseki's `X-OpenMetadata-Policy-Inexact` reaches a caller yet: the JDK query path does
not expose response headers and `executeSparqlQuery` returns a string, so surfacing either needs
that result type to change through `RdfRepository`, `RdfResource` and the MCP SPARQL tool; until
then a narrowed result looks complete to the caller and shows only in Fuseki's log. The fix for
#40591 takes effect only once the deployed `openmetadata/fuseki` image advertises version 2; the
image tag in this repository is not moved by this change. A Fuseki upgraded or rolled back under a
running server is picked up within five minutes, or at the first refused read. The cost of the
digest (for a version 2 graph read of a team set above 2,000 rows: a second `findToBatch` and one
reference load of up to 20,000 users per team set, membership generation and policy snapshot) and of
Fuseki's expansion per team set and snapshot is not measured in this record; raising the 20,000 ceiling is a cost decision, not a correctness one. A
protocol version above 2 is assumed to understand the leaf. SQL and search keep listing members
as before.

## Amendment

v2 2026-12-22: the plan's flag now reaches graph callers. The store reports whether the plan it
sent was exact, and the agent SELECT response and the MCP graph tools say when an answer may be
incomplete (ADR:2026-12-22-graph-reads-say-when-the-access-filter-may-hide-rows). Fuseki's
`X-OpenMetadata-Policy-Inexact` is still not read. The plain SPARQL, graph and insight
endpoints are for administrators only, whose reads are not filtered.
