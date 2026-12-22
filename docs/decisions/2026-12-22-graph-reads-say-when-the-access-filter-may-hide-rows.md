# Graph reads say when the caller's access filter may hide rows

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** OpenMetadata maintainers (search, graph and access control)
- **Guard:** `FusekiPolicyAstClientTest`, `AgentSparqlServiceTest`,
  `SparqlQueryToolAgentProfileTest`, `RdfGraphToolAccessTest`, `ToolOutputSchemaTest`
- **Related:** #40709, #40598, open-metadata/ai-platform#2476,
  ADR:2026-12-14-graph-reads-refer-to-large-teams-by-id,
  ADR:2026-12-01-rdf-sparql-reads-enforce-policy-ast-pushdown-on-fuseki

## Context

A non-admin graph read carries the caller's Policy AST, rendered as a lower bound. When the
renderer cannot state the caller's access exactly, the plan is marked not exact
(`PushdownPlan.exact() == false`): a team referred to by its member digest (`OWNER_IN_TEAM`),
a team whose members are not listed, or a condition the renderer approximates. Fuseki then answers
with the rows of that lower bound, never more than the caller may see, but possibly fewer. The
read returned a string, so the agent and MCP graph tools answered from such a result as if it were
complete.

## Decision

- The read reports whether its access filter was exact. `RdfStorageInterface.readSparqlQuery`
  returns `SparqlReadResult(body, exact)`; Fuseki storage sets `exact` from the plan it sent, and a
  read resent with the version 1 header carries the exactness of that header. A read the knowledge
  graph does not filter (administrator, system) is exact. `executeSparqlQuery` keeps returning the
  body for callers that do not report completeness.
- The server's own plan is the signal. It is known before Fuseki is called, so the JDK query path
  needs no response headers and Fuseki needs no change. Fuseki's `X-OpenMetadata-Policy-Inexact`
  is not read.
- The agent SELECT response (`POST /v1/rdf/sparql/agent` and the MCP `sparql_query` tool for
  non-administrators) carries the signal in its own optional field,
  `completeness.accessFilterExact`: `false` when the filter was not exact, absent when it was.
  It is not a new `reason` value, for two reasons. A row-limit cut and an inexact filter can both
  apply, and paging recovers the cut rows, so a cut answer stays `TRUNCATED` with
  `SERVER_ROW_LIMIT`, exact or not. And a client built with the older schema refuses an unknown
  enum value but can ignore an unknown field, so it can still read the answer. An answer that was
  not cut and is not exact is `UNKNOWN` with no reason; otherwise it is `COMPLETE`.
- The MCP `sparql_query`, `find_by_tag`, `entity_neighborhood` and `ontology_describe` answers set
  `warning` to one fixed sentence saying the answer may be incomplete for the caller when any read
  behind them had an inexact filter, and leave it null otherwise.
- No graph tool falls back to another read path. The tools have no database read of the same
  answer to fall back to; the `sparql_query` description tells the agent to say the answer may be
  incomplete or confirm it through the search or entity tools.

## Consequences

An answer that may be partial is labelled as such, and an exact one serializes as before. The
flag is conservative: a plan with the `OWNER_IN_TEAM` leaf is not exact even when the graph's
members match the digest and Fuseki answers exactly, so a caller whose policy refers to a large
team sees the label on every graph read. Reading Fuseki's inexact header instead would narrow it
to the reads Fuseki actually narrowed, but needs a query client that exposes response headers. The
plain `POST /v1/rdf/sparql` endpoint, the RDF graph and insight endpoints, and SQL-to-SPARQL are
for administrators only, whose reads are not filtered and so are exact.

Known gap: the graph filter is compiled without the reviewer override. A reviewer with no Allow
rule for an entity they review can read it over REST while the graph filter leaves it out, and
that read still counts as exact.
