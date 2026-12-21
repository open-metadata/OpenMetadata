# Search applies the same access rules as entity reads

- **Status:** Accepted
- **Revisions:** v1 2026-11-03 (initial); v2 2026-11-04 (a script is refused); v3 2026-11-04
  (query-string field names are read as the engine reads them); v4 2026-12-04 (matching on email
  moved to ADR:2026-12-04-every-caller-searches-user-email); v5 2026-12-10 (snapshot charts are
  filtered by the caller's policy, see
  ADR:2026-12-10-data-insights-snapshot-charts-apply-the-callers-search-policy); v6 2026-12-14
  (how long search follows an access-field change); v7 2026-12-18 (test result domain scope)
- **Deciders:** Mohit Yadav
- **Guard:** `SearchAccessRulesIT`, `McpSearchEmailIT`, `FieldVisibilityTest`,
  `SearchGatewayTest`, `ValueReadsTest`,
  `ElasticSearchRBACConditionEvaluatorTest.aTagConditionMatchesADocumentsOwnLabelsOrItsPolicyTags`,
  `BuildSearchIndexDocTest.aRunDocumentCarriesItsPipelinesAccessFields`,
  `SearchRepositoryBehaviorTest` (`bulkIndexPipelineExecutionsBuildsExecutionDocuments`,
  `tableTagOnlyChangeRebuildsColumnDocsUnderSearchAccessControl`),
  `PIIMaskerTest.aUserChangeEventIsMaskedAsAReadOfTheUserIs`,
  `AuditLogRepositoryTest` (`anEventAboutAUserListsItsEmailMaskedForCallersWhoDoNotReadEmails`,
  `anExportMasksUserEmailsForARequesterWhoDoesNotReadThem`)
- **Related:** open-metadata/openmetadata-collate#8018, open-metadata/openmetadata-collate#9307;
  ADR:2026-10-08-column-entries-carry-only-their-own-tags

## Context
With "Enable Roles & Policies in Search" on, search compiles the caller's policies into the query.
A condition can only test fields of the document it filters, and a rule on a resource covers only
the indexes mapped to it, so a document that copies part of an entity carries the fields that
entity's rules read, and its index is mapped to that entity. Other answers built from search
documents (Data Insights charts, vector search) apply the same policies, and a field masked on
entity reads, a user's email, is masked in search and in the event listings too.

## Decision
- A pipeline run document carries its pipeline's owners, domains, tags (its tasks' included),
  tier, certification and service, and the run index is a child of `pipeline` for search access
  control. A change to one of those fields on the pipeline re-stamps its runs, and reindexing
  pipelines re-stamps the runs of each batch, which also fills in runs written before. A
  table-observability document in the same index carries the pipeline's fields; one whose pipeline
  does not resolve is not written.
- Table and column documents carry `policyTags`, every tag the table's own endpoints decide on;
  column documents compute the table's `policyTags` once per table. `matchAnyTag` and
  `matchAllTags` match a document's own labels or its `policyTags`.
- Live Data Insights charts aggregate under the caller's search access policies and honor the
  caller's filter. Charts and previews that read from snapshots are not covered by those policies:
  for a caller under search access control, such a chart or preview scoped by the caller's own
  filter comes back empty, never unscoped. A streaming session is joined only by the user who
  started it, with the same filter.
- Vector search keeps only the hits the caller may view.
- Any user can search for other users by name or display name. Explicit access policies on user entities still determine which matches the caller may see.
  For callers other than admins and bots, a search that can reach user documents (the user index
  by name or alias, or a wildcard matching it) returns `email` in no hit, top hit or sort value and
  matches on it nowhere: free text searches the user index without its email fields, and a query,
  filter, sort, field query or aggregation that names an email field (`email`, a sub-field, or a
  field pattern matching one, with a query string's escapes resolved as the engine resolves them),
  searches every field, runs a script (which can build a field name
  at run time), or carries a filter that is not plain JSON is refused with 400 on every search
  endpoint. An NLQ translation that names one runs as keyword
  search instead. Values are not references: a filter on a column called `email` or on the tag
  `PII.Email`, or an address typed as free text, is an ordinary search. For the same callers, the
  audit-log and alert event listings mask user emails, the audit-log summary included, and so does
  the audit-log export.

## Consequences
- Documents written before this change get the new fields from a reindex; until then they are
  filtered on what they carry.
- While access control is off, a table's tag change reaches its column entries' `policyTags` at
  their next rebuild (a column change or a reindex), so turning access control on calls for a
  reindex.
- A change that reaches a pipeline without updating it (a domain or owner inherited from its
  service, the bulk and domain-move paths) reaches its runs at the pipeline's next update or the
  next reindex.
- A reference to an email field is refused rather than dropped, so a client that ORs an email
  clause into a user search gets a 400 for such a caller. The Settings → Bots search does, so a
  non-admin allowed to view bots gets an error there until it sends that clause for admins only.
- A new index that copies part of an entity copies the fields that entity's rules read and is
  registered as its child for search access control.

## Amendment (v4, 2026-12-04)
Every caller may now match on user email; the value is still hidden from callers who are neither
admins nor bots, and sorting, aggregating or scripting on it is refused. The refusal of searches that
name an email field, search every field, run a script or carry a non-JSON filter is withdrawn. See
ADR:2026-12-04-every-caller-searches-user-email. The other rules of this record stand.

## Amendment (v5, 2026-12-10)
Charts and previews that read from snapshots now aggregate under the caller's search access policy,
rendered for the snapshot copy, and are refused (403) when that policy cannot be judged exactly on
it. The rule that such a chart or preview scoped by the caller's own filter comes back empty is
withdrawn. See ADR:2026-12-10-data-insights-snapshot-charts-apply-the-callers-search-policy. The
other rules of this record stand.

## Amendment (v6, 2026-12-14): how long search follows an access-field change

Search filters on the owners, domains and tags a document carries, and the entity read checks the
live entity. Keyword search filters its rows, totals and facets on the fields each document
carries, so all three follow the document; endpoints that also check each result live (vector
search, Collate hybrid search) correct the rows but not the counts. Vector search returns no row
the caller may not view; its totals can still count such rows, a page can come back short, and an
asset the caller has just gained can be missing until its chunk is rewritten. In short, rows as
well as counts can reflect the previous access until the documents are rewritten. A count says how
many matching documents exist, and a facet bucket names the value it groups by; neither returns an
asset's name or content. The decision (open-metadata/openmetadata-collate#9307) is to keep the
engine's counts, not to check every matching asset on each request, and to state the window.

Measured on the integration stack on an idle laptop (MySQL + Elasticsearch 9.3, PostgreSQL +
OpenSearch 3.10; `32fb58dace9`, main on 2026-12-11), so a lower bound and not production. These
are measured times, not an upper bound; this record sets none. Timed for a change that removes
access; the reverse was not timed.

- **An entity's own owner, domain or tag change:** keyword search results, total and the
  entity-type facet count were right on the first request after the change returned (0 stale of
  90 trials per engine, at about 20 ms resolution), because the search write is synchronous.
  Totals that count vector chunks follow the entity's chunk documents, which are rewritten in the
  background (owner, domain and tag names are part of the embedded text, so this is a re-embed):
  p50 0.86 to 0.94 s, max 1.1 s with a local embedding model (n = 30 per field per engine). It
  waits on the embedding provider; while the provider is unavailable the chunk keeps its former
  fields until it is next rewritten (read from code). Load or a remote provider lengthens it.
- **A parent's change (schema, database or service owner or domain):** the children's table and
  column documents are updated by a background update-by-query: p50 1.6 to 3.1 s at 1,000 tables,
  max 3.9 s (n = 5 per case; owner and domain changes only; a measurement, not an upper bound).
  As of 2026-12-14, main does not update the children's vector chunks on a parent change (0 of 1,000
  after 15 s at the measured commit), so vector search for those children follows the former
  values until the child's chunk is next rewritten or the index is rebuilt. #40571, open at the
  time of this amendment, changes this to a background rewrite of the chunks' access fields (4 to
  7 s at 1,000 children, 21 to 23 s at 10,000, measured there).
- **Caches** (read from code, not measured; they govern the rows that endpoints check live as well
  as the counts): a policy, role, team or user change: compiled policies are cached 2 minutes and
  user contexts 15 minutes, dropped at once on the server that took the write. With Redis, other
  servers are told by publish and subscribe (best effort; a missed message falls back to the time
  to live); without Redis they wait it out. An entity's own change: the entity cache (30 s by
  default) follows the same rule.

## Amendment (v7, 2026-12-18)
The top-level domains in a test result document come from the table the test case currently
tests. The named result endpoint uses that table to authorize the read. The embedded test case
carries its own effective domains.

Historical results follow changes to the linked table and its domains. Moving a case also refreshes
the table, database, schema, service and test suite references copied onto its results. A live result
write checks the scope against the database after writing so a delayed write follows the current link.

A service, database, or schema domain change queues a `TEST_RESULT_SCOPE_REFRESH` job after
commit. Renaming or deleting a domain also queues refreshes for its referring assets. Deletion
captures those assets before removing the relationship so they can be checked for inherited domains
after commit. The managed worker tracks job state and heartbeats.

- **Per-server concurrency.** Each server runs at most one `TEST_RESULT_SCOPE_REFRESH` job at a
  time so other background jobs can use the remaining worker slots.
- **Batch sizes.** Reconciliation reads up to 250 test cases per page to bound the map of their
  scopes. It pages result IDs by `(entityFQNHash, timestamp)` and matches at most 500 result IDs
  per search request, even for one case with a long history. Both the live and staged indexes can
  contain those IDs during a rebuild.
- **Retry budget.** Each source gets up to 3 attempts total. The job continues processing its other
  sources and schedules only the failed sources to retry after a 10-second delay. Each attempt
  reads the current scope. A third failure leaves the job failed and ends automatic retries for
  that source. Result documents can keep their previous scope until a later refresh or rebuild
  succeeds.

An upgrade stages a new index because the old dynamic domain ID mapping cannot be changed in place.
Each bulk item must be acknowledged by the staged index before the backfill finishes. The live
write retry queue serves a different index and cannot complete the backfill. After the last bulk
write is acknowledged, reconcile the staged result scopes from the linked tables and test cases
before swapping aliases. A reconciliation failure aborts promotion and leaves the live index
serving. Bootstrap can promote its empty index before test case repositories are registered.
