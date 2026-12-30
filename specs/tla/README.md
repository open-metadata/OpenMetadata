# OpenMetadata TLA+ Formal Specifications

This directory holds executable [TLA+](https://lamport.azurewebsites.net/tla/tla.html) specifications verified by the **TLC** model checker. `TlaSpecificationsTest` model-checks every spec as part of the `openmetadata-service` unit tests, so a broken invariant fails the backend unit-test check on every PR.

## When to write or update a TLA+ spec

Use TLA+ for **stateful, concurrent, or protocol-level invariants** where interleavings and subtle algebra bugs escape unit/integration tests:

- Multi-layer cache invalidation, non-atomic read/write races, generation-bump ordering, and cross-pod convergence (`rbac/RbacCacheConsistency.tla`).
- Compiler soundness & polarity-aware approximation algebra (`rbac/PolicyPushdownBounds.tla`).
- OpenMetadata RBAC topology semantics: team/domain hierarchies, owning-team denies, `matchTeam()` exact vs. truncated expansion, impersonation, and cross-resource isolation (`rbac/RbacAuthorizationModel.tla`).
- Future distributed workflows: search index blue/green promotion, reindex leases/locks, Fuseki live write-patch ordering.

**Closing the spec-to-code gap:** TLA+ proves properties of the *abstract model*, not Java bytecode. Pair every TLA+ spec with an executable differential/property test against the real Java classes (for example, `PolicyPushdownSoundnessTest.java` mirrors `PolicyPushdownBounds.tla` and `RbacAuthorizationModel.tla` directly on `RowFilterCompiler`, `SearchPolicyPushdown`, and `FusekiPolicyAstRenderer`).

## Running TLC locally

```bash
mvn test -pl openmetadata-service -Dtest=TlaSpecificationsTest
```

TLC releases are not on Maven Central, so `openmetadata-service/pom.xml` fetches the pinned `tla2tools.jar` with `download-maven-plugin`, checks its SHA-256 and caches it in the local Maven repository; the test then runs TLC in a child JVM against every `*.cfg` under `specs/tla/` (one JUnit test per model). A failure prints TLC's counterexample trace.

## Specifications

| Spec | Invariants & Properties Verified | Mirroring Java Code |
| --- | --- | --- |
| `rbac/PolicyPushdownBounds.tla` | `NoLeakLowerBound`, `NoFalseDropUpperBound`, `ExactPlanBijection` across `ALLOW`, `DENY`, owning-team `DENY`, `&&`, `||`, `!`, `==`, ternary, and `Approx(lower, upper)` | `RowFilterCompiler`, `SearchPolicyPushdown`, `FusekiPolicyAstRenderer`, `SqlRowFilterRenderer`, `PolicyPushdownSoundnessTest` |
| `rbac/RbacAuthorizationModel.tla` | `NoLeakSearchLowerBound`, `NoFalseDropSqlUpperBound`, `ExactExpansionBijection`, `CrossResourceIsolation` across team/domain hierarchies, owning-team denies, `matchTeam()`, impersonation, and multi-resource rules | `RowFilterCompiler`, `ConditionTranslator`, `SearchPolicyPushdown`, `PolicyPushdownSoundnessTest` |
| `rbac/RbacCacheConsistency.tla` | `NoStaleEntryUnderCurrentGeneration`, `NoCrossContextCollision`, `ConvergedReadsAreFresh`, and liveness `InvalidationsEventuallyDelivered` under split-phase non-atomic reads/writes across 2 pods and direct/impersonated contexts | `SubjectCache`, `RevocableLoadingCache`, `TeamPolicySnapshot`, `PolicyPushdownCache`, `ServiceAttributeResolver` |
| `rbac/AccessScopeBoundary.tla` | `NoNullScopeExecution`, `NoUnfilteredNonAdminRead`, `UnfilteredOnlyAdminOrSystem`, `UnsupportedBackendRejectsNonAdmin`, `PrivateFieldRefAlwaysRefusedForNonAdminUser`, `NonAdminUserReadsExcludeEmail`, `NonAdminOntologyConceptExcludesBoundAssets` | `AccessScope`, `ScopedSearchClient`, `PrivateSearchFields`, `SearchClient`, `RdfStorageInterface`, `SearchClientAccessBoundaryTest` |
| `rbac/FusekiAuthIndexMvcc.tla` | `ReaderAlwaysMatchesOwnMvccSnapshot`, `CompactionNeverServesOldNodeIds`, `CacheNeverRegressesWithinInstance` across 3 concurrent readers, MVCC writes, and TDB2 compaction switches | `open-metadata/jena#25` `AuthIndexRegistry`, `AuthIndex`, `PolicyFilteredQuery`, `FusekiPolicyAstClientTest` |
| `rbac/RdfProjectionAndGuard.tla` | `PreUpgradeNeverServesNonAdmin`, `PartialRebuildNeverUpgradesPreUpgradeGraph`, `ReturnedQueryWasReadyAndVersioned`, `WorkerAlwaysSeesExactCallerImpersonation`, `IdleWorkerNeverRetainsImpersonation` across pre-upgrade graphs, partial/full rebuilds, live write failures, two-phase readiness checks, and reused guard workers | `RdfProjectionStateResolver`, `RdfIndexApp`, `RdfProjectionHealth`, `AgentSparqlService`, `SparqlQueryExecutionGuard`, `ImpersonationContext` |
