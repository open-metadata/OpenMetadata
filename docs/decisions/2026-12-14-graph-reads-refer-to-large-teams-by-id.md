# Graph reads refer to large teams by id and a member digest

- **Status:** Accepted
- **Revisions:** v1 2026-12-14 (initial)
- **Deciders:** OpenMetadata maintainers (search, graph and access control)
- **Guard:** `FusekiOwnerInTeamRendererTest`, `FusekiPolicyHeaderSizeTest`,
  `TeamMemberLoadingTest`, `MembershipDigestTest` (the vector is shared with the Fuseki extension's
  `MembershipDigestTest`), `FusekiWriteCapabilitiesTest.policyAstVersionDecidesWhetherTeamsAreSentById`
- **Related:** #40591, open-metadata/jena `openmetadata/owner-in-team`

## Context

A non-admin SPARQL read carries its policy in the `X-OpenMetadata-Policy-Ast` header, and the
Fuseki extension refuses a header over 128 KiB. `matchTeam()` listed the owner id of every live
member of the policy's team subtree, about 78 bytes each, so a team of 1,680 or more members made
the read fail with HTTP 400. Above `MAX_SUBTREE_USERS` (2,000) members were not listed at all and
rows owned by members were hidden.

Fuseki cannot simply resolve membership from its own graph: membership reaches the graph
asynchronously, and a graph that still lists a removed member would grant more than REST, in an
allow and under a `NOT` alike.

## Decision

- Fuseki advertises Policy AST protocol version 2 (`X-OpenMetadata-Policy-Ast: 2` on `OPTIONS`).
  Only against version 2 does OpenMetadata send the leaf
  `{"op":"OWNER_IN_TEAM","teams":[<sorted team ids>],"members":"<digest>"}`; against version 1 the
  header is the same as before. Plans for the two versions are cached under different scopes.
- `members` is the lowercase hex SHA-256 of the distinct, lowercased, sorted live member user ids
  joined by `\n` (the empty set digests the empty string). OpenMetadata computes it from the
  database with the same query and cache as before. Fuseki computes it over the users its graph
  links to the teams (`om:memberOf`, `om:hasMember`, `om:has`) and uses the graph's members only
  when the digests are equal.
- On a mismatch Fuseki takes the bound that can only narrow the result: the teams' own rows, or,
  under a `NOT`, every owned row. It logs one warning per team set and index snapshot and answers
  with `X-OpenMetadata-Policy-Inexact: 1`.
- A team set of at most 200 live members is still listed exactly; a larger one is sent as the leaf.
  If the header still exceeds 96 KiB, the largest listed team sets switch to the leaf, one at a
  time, until it fits.
- `MAX_DIGEST_USERS = 20,000`: OpenMetadata loads and digests up to 20,000 live members of a team
  set; between 2,001 and 20,000 it keeps only the digest. Above 20,000 nothing is loaded and the
  team-ids-only lower bound applies, as before. The leaf is used only when rendering the lower
  bound.

## Consequences

The header no longer grows with team size: a team of any size up to 20,000 members costs under
300 bytes. While the graph lags the database, member-owned rows are hidden for policies that use
`matchTeam()` on a team sent as the leaf (more than 200 members, or switched to fit 96 KiB), where
the listed form was exact regardless of the graph; no read sees more than REST allows.
OpenMetadata does not yet read `X-OpenMetadata-Policy-Inexact`: the JDK query path does not expose
response headers, so surfacing it needs the query client and the `executeSparqlQuery` result to
change. The 20,000 ceiling bounds one `findToBatch` and one entity-reference load per membership
generation; raising it is a cost decision, not a correctness one. SQL and search keep listing
members as before.
