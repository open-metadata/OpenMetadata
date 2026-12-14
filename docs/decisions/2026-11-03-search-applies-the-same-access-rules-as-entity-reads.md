# Search applies the same access rules as entity reads

- **Status:** Accepted
- **Revisions:** v1 2026-11-03 (initial); v2 2026-11-04 (a script is refused); v3 2026-11-04
  (query-string field names are read as the engine reads them); v4 2026-12-04 (matching on email
  moved to ADR:2026-12-04-every-caller-searches-user-email); v5 2026-12-10 (snapshot charts are
  filtered by the caller's policy, see
  ADR:2026-12-10-data-insights-snapshot-charts-apply-the-callers-search-policy); v6 2026-12-14
  (how long counts can lead the hits after an access-field change)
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

## Amendment (v6, 2026-12-14): how long counts can lead the hits after an access-field change

Search filters on the owners, domains and tags a document carries, and the entity read checks the
live entity, so for a restricted caller a total or a facet count can be higher than the rows the
caller may view while a document still carries a former value. Rows returned by endpoints that
check each result against live permissions (vector search) are not affected, only the counts. The
decision (open-metadata/openmetadata-collate#9307) is to keep the engine's counts, not to check
every matching asset on each request, and to state the window. Measured on the integration stack
on an idle laptop (MySQL + Elasticsearch 9.3, PostgreSQL + OpenSearch 3.10), so a lower bound and
not production:

- **An entity's own owner, domain or tag change:** keyword search results, total and facet counts
  were right on the first request after the change returned (0 stale of 90 trials per engine, at
  about 20 ms resolution), because the search write is synchronous. Totals that count vector chunks follow
  the entity's chunk documents, which are restamped in the background: p50 0.86 to 0.94 s, max
  1.1 s (n = 30 per engine); a remote embedding provider or load lengthens it.
- **A parent's change (schema, database or service owner or domain):** the children's table and
  column documents are updated by a background update-by-query: p50 1.6 to 3.1 s at 1,000 tables
  (max 3.9 s). On main the children's vector chunks are not updated by a parent change (0 of
  1,000 after 15 s), so vector search totals for them stay as they were until a child is written or
  reindexed. #40571 (open, not merged) changes this to a background rewrite of the chunks' access
  fields (4 to 23 s measured there).
- **Caches:** policies are cached for 2 minutes and user contexts for 15 minutes. Both are dropped
  at once on the server that wrote the change; with Redis the other servers are told by publish
  and subscribe, and without Redis another server waits out the time to live. Read from code, not
  measured.
