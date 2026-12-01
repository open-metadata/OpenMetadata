# Non-admin RDF SPARQL reads enforce Policy AST pushdown on Fuseki

- **Status:** Accepted
- **Revisions:** v1 2026-12-01 (initial)
- **Deciders:** OpenMetadata backend maintainers
- **Guard:** `FusekiPolicyAstClientTest`, `RdfResourcePolicyPushdownTest`, `AgentSparqlServiceTest`, `RdfProjectionStateResolverTest`, `SparqlQueryToolAgentProfileTest`, `SparqlQueryToolPolicyPushdownTest`, and `./scripts/run_tla_check.sh` (`specs/tla/rbac/FusekiAuthIndexMvcc.tla`, `specs/tla/rbac/RdfProjectionAndGuard.tla`)
- **Related:** PR #39493, open-metadata/jena#25, ADR:2026-11-30-all-rbac-pushdowns-compile-from-one-policy-ast, ADR:2026-12-01-search-and-rdf-reads-enforce-explicit-access-scope

## Context

`ADR:2026-11-30-all-rbac-pushdowns-compile-from-one-policy-ast` added `FusekiPolicyAstRenderer`, and `ADR:2026-12-01-search-and-rdf-reads-enforce-explicit-access-scope` established `AccessScope` across search and RDF read boundaries, but free-form agent SPARQL queries over Apache Jena Fuseki still lacked a formal wire contract, projection tag contract, capability check, and upgrade gate between OpenMetadata and the `open-metadata/jena#25` Fuseki `AuthIndex` plugin.

## Decision

1. **`X-OpenMetadata-Policy-Ast` header and capability negotiation.** Non-admin RDF SPARQL reads (`AccessScope.User` where `!subject.isAdmin()`) compile the caller's `VIEW_BASIC` Policy AST via `ListAccess.forFuseki` (`Bound.LOWER_BOUND`) and send it in the `X-OpenMetadata-Policy-Ast` HTTP request header. `FusekiPolicyAstRenderer` enables `JsonWriteFeature.ESCAPE_NON_ASCII` so all non-ASCII policy values (such as CJK domain names or Latin-1 tags) are serialized as 7-bit ASCII `\uXXXX` JSON escapes safe for JDK `HttpClient` and unambiguous UTF-8 decoding in Fuseki. `FusekiWriteCapabilities` negotiates pushdown support by checking for a positive `X-OpenMetadata-Policy-Ast` header on `OPTIONS /<dataset>/data`.
2. **Fail-closed on unsupported backends.** Non-admin user scopes fail closed with `RdfStorageUnsupportedException` both in the default `RdfStorageInterface.executeSparqlQuery(..., AccessScope)` implementation and in `JenaFusekiStorage` whenever the target Fuseki dataset does not advertise `X-OpenMetadata-Policy-Ast`. Admin callers and explicit `AccessScope.System` scopes omit the header and execute unfiltered.
3. **Flattened `om:policyTagFQN` projection and persisted authorization-projection version gate.** `RdfPropertyMapper` emits every policy-relevant tag (root entity tags and nested child tags such as columns and ML features, via `SearchIndexUtils.policyTagFqns`) as `om:policyTagFQN` string literals directly on the entity subject URI so Fuseki's `AuthIndex` evaluates the exact same tag set as ES/OS and SQL. `RdfIndexApp` persists `authProjectionVersion = 1` in `SuccessContext` when a run covers all entity types; `RdfProjectionStateResolver` treats completed pre-upgrade runs missing `authProjectionVersion >= 1` as `DEGRADED`, gating non-admin REST/MCP SPARQL queries until a full `RdfIndexApp` rebuild populates `om:policyTagFQN`.
4. **Impersonation attribution across the execution guard.** `AgentSparqlService` wraps the task submitted to `SparqlQueryExecutionGuard` with `ImpersonationContext.propagateResult(...)` so `SubjectCaller` and `PolicyPushdownCache` see the caller's exact impersonation state on worker threads and clear it on exit.
5. **MVCC and compaction cache safety.** The paired Fuseki `AuthIndexRegistry` (`open-metadata/jena#25`) keys cached snapshots by `(tdbInstance, tdbDataVersion)` and refuses to cache a build whose TDB2 instance is no longer the active instance on the switchable container (`currentTdb != tdb`), preventing retired pre-compaction readers from overwriting or regressing the active instance's cache (verified with 3 concurrent readers in `specs/tla/rbac/FusekiAuthIndexMvcc.tla`).

## Consequences

- Deploying OpenMetadata with non-admin agent SPARQL enabled requires `openmetadata/fuseki` with the `open-metadata/jena#25` extension module; stock Fuseki fails closed for non-admin reads instead of leaking unfiltered triples.
- Upgrading an existing RDF deployment transitions the projection to `DEGRADED` for non-admin queries until a full `RdfIndexApp` rebuild writes `om:policyTagFQN` and stamps `authProjectionVersion = 1`.
- Policies with Unicode domain, tag, or service names transmit safely over HTTP headers without JDK header rejection or Latin-1 decoding drift.
