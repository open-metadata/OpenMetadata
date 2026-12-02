# Search reads enforce an explicit AccessScope and ratchet out raw client escapes

- **Status:** Accepted
- **Revisions:** v1 2026-12-01 (initial), v2 2026-12-01 (scoped to Search with RDF follow-up, documented `enableAccessControl`, audited `AccessScope.System`, per-file count ratchets, and remaining read-surface inventory)
- **Deciders:** OpenMetadata backend maintainers
- **Guard:** `AccessScopeTest`, `SearchResourceTest`, `SearchClientAccessBoundaryTest` (`SearchAccessBoundaryScanner` across `openmetadata-service` and `openmetadata-mcp`), `ElasticSearchFieldQueryTest`, `OpenSearchFieldQueryTest`, `ElasticSearchPrivateFieldsTest`, `OpenSearchPrivateFieldsTest`, and `./scripts/run_tla_check.sh` (`specs/tla/rbac/AccessScopeBoundary.tla`)
- **Related:** PR #39346, PR #39489, PR #39493 (RDF/Fuseki follow-up), ADR:2026-11-30-all-rbac-pushdowns-compile-from-one-policy-ast, ADR:2026-11-23-search-clients-render-typed-builders-as-query-dsl

## Context

`ADR:2026-11-30-all-rbac-pushdowns-compile-from-one-policy-ast` unified how RBAC filters compile into one Policy AST and cache, but left enforcement opt-in at individual read call sites: `SearchClient` exposed subjectless read overloads and low-level escape hatches (`getHighLevelClient`, `getLowLevelClient`, `rawSearchRequest`), callers could pass literal `null` as `SubjectContext`, and default subject-aware methods on custom backends silently dropped the subject and fell back to unfiltered reads. RDF/Fuseki (`RdfStorageInterface.executeSparqlQuery`) shares the same `AccessScope` type and is implemented in the stacked follow-up PR #39493.

## Decision

1. **Explicit `AccessScope` on Search reads (RDF planned in PR #39493).** Every scoped read carries a non-null `AccessScope` (`AccessScope.forUser(SubjectContext)`, `AccessScope.forSecurityContext(SecurityContext)`, or `AccessScope.system("<non-blank-reason>")`). A `null` scope is rejected fail-closed. Every `AccessScope.System` creation increments Micrometer counter `search.access_scope.system` (tagged by `reason`), logs at DEBUG, and is ratcheted per file in `SearchClientAccessBoundaryTest` so new system bypasses require explicit review. When "Enable Roles & Policies in Search" (`SearchUtils.isAccessControlEnabled()`) is on, non-admin (human and bot) `AccessScope.User` queries always inject the compiled RBAC policy (failing closed to `match_none` if compilation returns null). When that setting is off, RBAC clause injection is skipped per the product setting while `PrivateSearchFields`, `AuditReportSearchVisibility`, and `ContextMemorySearchVisibility` remain unconditionally enforced.
2. **Uniform scope-bound `ScopedSearchClient`.** Both `SearchClient.forScope(AccessScope)` and `SearchRepository.forScope(AccessScope)` return a `ScopedSearchClient` with the same disabled-column-index guard, canonical `PrivateSearchFields` validation (covering search, preview, field/terms, offset/deep pagination, nested `SearchAggregation` trees, `top_hits` source exclusions, and live Data Insight charts), and permitted-field query expansion for unqualified aggregation queries/filters. Legacy subjectless `searchByFieldWithOptions` and `searchByTerms` overloads are removed.
3. **Fail-closed interface defaults with typed HTTP 503.** Default subject-aware and `AccessScope`-aware read methods on `SearchManagementClient`, `AggregationManagementClient`, and `DataInsightAggregatorClient` refuse unsupported non-admin (or null `SubjectContext`) reads with JAX-RS `ServiceUnavailableException` (HTTP 503) instead of falling back to unfiltered overloads or surfacing a raw 500 `UnsupportedOperationException`.
4. **Reusable per-file count ratchet across modules.** `SearchAccessBoundaryScanner` (published in `openmetadata-service`'s `test-jar` for downstream modules and run directly against both `openmetadata-service` and `openmetadata-mcp`) enforces per-file count caps on raw ES/OS client imports, low-level escapes (`getHighLevelClient`, `getLowLevelClient`, `rawSearchRequest`), legacy subjectless reads (including `listWithOffset` and `listWithDeepPagination`), and `AccessScope.system(...)` calls, plus zero tolerance for null subjects (literal or null-assigned local variables) and unscoped search read method references.

## Migration Inventory & Follow-ups

- **User-facing paths migrated in PR #39489:** `SearchResource` (`search`, `getEntityTypeCounts`, `previewSearch`, `searchByField`, `searchBySourceUrl`).
- **Remaining user-facing paths to migrate in follow-ups:** `SearchResource` (`aggregate`, `exportSearchResults`, `searchWithNLQ`), `DataInsightSystemChartResource` / `DataInsightCustomChartRepository` live chart reads, `LineageResource`, and MCP search tools.
- **Read methods still outside `ScopedSearchClient` (planned follow-ups):** `searchWithNLQ`, `searchWithDirectQuery`, `searchLineage*`, `searchPlatformLineage`, `searchDataQualityLineage`, `searchEntityRelationship*`, `searchPageHierarchy` / `listPageHierarchy*`, `listDataInsightChartResult`, `searchSimilarContextMemories`, `fetchDIChartFields`, and a scoped `rawSearch` entry point (or engine-package typed methods) to replace remaining `rawSearchRequest` callers.
- **Long-term enforcement:** Migrate the source-level `SearchAccessBoundaryScanner` ratchet to an ArchUnit bytecode type-graph rule once the remaining allowlisted callers are drained.

## Consequences

- New features in `openmetadata-service` and `openmetadata-mcp` cannot silently introduce raw ES/OS reads, new `AccessScope.system(...)` escapes, or bypass `PrivateSearchFields` / disabled-column-index guards, and allowlisted files cannot increase their escape counts.
- Custom or test `SearchClient` implementations fail closed with HTTP 503 on non-admin or null-subject reads unless they explicitly implement policy pushdown.
- Any new engine-specific request shape must live inside `org.openmetadata.service.search.{elasticsearch,opensearch}` behind a typed `SearchClient` method accepting `AccessScope` (or `ScopedSearchClient`) rather than calling `rawSearchRequest` from application packages.
