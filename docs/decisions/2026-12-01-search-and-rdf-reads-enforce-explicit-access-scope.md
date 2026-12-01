# Search and RDF reads enforce an explicit AccessScope and ratchet out raw client escapes

- **Status:** Accepted
- **Revisions:** v1 2026-12-01 (initial)
- **Deciders:** OpenMetadata backend maintainers
- **Guard:** `AccessScopeTest`, `SearchClientAccessBoundaryTest`, `ElasticSearchFieldQueryTest`, `OpenSearchFieldQueryTest`, and `./scripts/run_tla_check.sh` (`specs/tla/rbac/AccessScopeBoundary.tla`)
- **Related:** PR #39346, PR #39489, ADR:2026-11-30-all-rbac-pushdowns-compile-from-one-policy-ast, ADR:2026-11-23-search-clients-render-typed-builders-as-query-dsl

## Context

`ADR:2026-11-30-all-rbac-pushdowns-compile-from-one-policy-ast` unified how RBAC filters compile into one Policy AST and cache, but left enforcement opt-in at individual read call sites: `SearchClient` exposed subjectless read overloads and low-level escape hatches (`getHighLevelClient`, `getLowLevelClient`, `rawSearchRequest`), several callers passed literal `null` as `SubjectContext`, and default subject-aware methods on custom backends silently dropped the subject and fell back to unfiltered reads. The same gap existed on the RDF/Fuseki read boundary (`RdfStorageInterface.executeSparqlQuery`).

## Decision

1. **Explicit `AccessScope` on Search and RDF reads.** Every scoped read carries a non-null `AccessScope` (`AccessScope.forUser(SubjectContext)` or `AccessScope.system("<non-blank-reason>")`). A `null` scope is rejected fail-closed. Unfiltered execution is permitted only for verified admins or explicit `AccessScope.System` scopes with an audit reason.
2. **Scope-bound `ScopedSearchClient` with full repository guards.** `SearchClient.forScope(AccessScope)` and `SearchRepository.forScope(AccessScope)` return a `ScopedSearchClient` that binds one `AccessScope`, enforces `PrivateSearchFields` reference validation on every read/aggregation/field/terms call, applies the disabled-column-index guard when constructed from `SearchRepository`, and routes through engine implementations that mark audit-report visibility resolved when `AccessScope.User` is evaluated.
3. **Fail-closed interface defaults.** Default subject-aware / `AccessScope`-aware read methods on `SearchManagementClient`, `AggregationManagementClient`, `DataInsightAggregatorClient`, and `RdfStorageInterface` refuse non-admin user scopes with `UnsupportedOperationException` / `RdfStorageUnsupportedException` instead of falling back to unfiltered overloads.
4. **Ratchet boundary outside engine packages.** Outside `org.openmetadata.service.search.{elasticsearch,opensearch,vector}`, no new Java file may import raw `es.co.elastic.clients.*` / `os.org.opensearch.client.*` clients, call `getHighLevelClient()` / `getLowLevelClient()` / `rawSearchRequest(...)`, pass literal `null` to search/aggregation/DI reads, or invoke legacy subjectless `searchByFieldWithOptions`/`searchByTerms`. Existing callers remain on the explicit allowlist in `SearchClientAccessBoundaryTest` while migrated. `rawSearchRequest` + `SearchClient.getQueryDsl()` (`ADR:2026-11-23-search-clients-render-typed-builders-as-query-dsl`) remains supported for the allowlisted internal/validation/test-support callers and engine-package helpers, not for new user-facing read endpoints outside the search engine packages.

## Consequences

- New features and agent tools cannot silently introduce unfiltered ES/OS or RDF reads or bypass `PrivateSearchFields` validation.
- Custom or test `SearchClient` / `RdfStorageInterface` implementations fail closed on non-admin user reads unless they explicitly implement policy pushdown.
- Any new engine-specific request shape must live inside `org.openmetadata.service.search.{elasticsearch,opensearch}` behind a typed `SearchClient` method accepting `AccessScope` (or `ScopedSearchClient`) rather than calling `rawSearchRequest` from application packages.
