# All RBAC pushdowns compile from one Policy AST and share one generation-keyed cache

- **Status:** Accepted
- **Revisions:** v1 2026-11-30 (initial); v2 2026-11-30 (source-stamp TTL/revision invariant, domain FQN keying, and `auditReport` per-row guard); v3 2026-12-01 (vector/chunk `knn.filter` AST pushdown and removal of Java post-filtering in `VectorSearchResource`)
- **Deciders:** OpenMetadata backend maintainers
- **Guard:** `PolicyPushdownTest`, `PolicyPushdownSoundnessTest` (`staggeredExpiryNeverExtendsCachedPlanPastSourcePolicyOrTeamSnapshotTtl`, `renamingDomainWithSameIdInvalidatesCachedSqlAndSearchPlans`), `AuditReportAccessTest`, `VectorSearchRbacPushdownTest`, `VectorSearchResourceTest`, `SearchAccessRulesIT`, `ListRowPolicyConditionsIT`, and `./scripts/run_tla_check.sh` (CI `tla-check`)
- **Related:** PR #37800, ADR:2026-11-13-a-listing-filters-its-rows-in-sql-compiled-from-the-callers-policies

## Context

List endpoints (PR #37800) compiled caller policies through `RowFilterCompiler` + `RowPredicate`, while search maintained a separate 616-line SpEL-to-DSL translator (`RBACConditionEvaluator`), and the upcoming Fuseki/knowledge-graph and hybrid-search paths each threatened to add a third and fourth compiler. Having parallel compilers caused real authorization drift: search silently dropped owning-team denies, `matchTeam()`, `noDomain()`, sub-domain hierarchy in `hasDomain()`, and impersonation predicates; callers with zero `ALLOW` rules failed open to `match_all`; and OpenSearch cached compiled RBAC queries separately from Elasticsearch, SQL, and Fuseki while omitting `ImpersonationContext.getImpersonatedBy()` and team-membership invalidations from its cache key.

## Decision

1. **One compiler and Policy AST IR (`RowFilterCompiler` + `RowPredicate`).** Every RBAC pushdown backend compiles caller policies through `ConditionTranslator` (covering every `RuleEvaluator` `@Function` and every boolean/list/ternary/bare-identifier SpEL construct allowed by `ExpressionValidator`) into `RowPredicate`.
2. **Pluggable polarity-aware pushdowns (`PolicyPushdown<Q>`).** Backends implement `PolicyPushdown.render(RowPredicate, Bound)`:
   - SQL listings use `Bound.UPPER_BOUND` (superset of readable rows, never dropping a row; per-row `PolicyEvaluator` checks any inexact leaf). Non-admin `Entity.AUDIT_REPORT` listings remain on `CallerScope.eachRowChecked()` so `AuditReportAccess` requester isolation always runs until that restriction is compiled.
   - Search (Elasticsearch/OpenSearch), vector/hybrid `knn.filter` (`SearchPolicyPushdown.Target.VECTOR_INDEX` via `VectorSearchRbacFilter`), and Fuseki (`FusekiPolicyAstRenderer`) use `Bound.LOWER_BOUND` (fail-closed subset; never leaks a denied entity). Vector chunk documents carry the full RBAC field set (`CHUNK_DOC_VERSION = 9`: `domains.{id,fullyQualifiedName}`, `owners.type`, `reviewers.id`, `service.id`, `policyTags`) via zero-re-embed `RESTAMP`, removing per-hit Java post-filtering from `VectorSearchResource`.
   - `matchTeam()` expands team subtrees and bounded live members (`TeamPolicySnapshot.MAX_SUBTREE_USERS = 1000`) on the AST for non-SQL engines, falling back to polarity-aware bounds when truncated.
3. **One bounded cache (`PolicyPushdownCache`).** SQL (`ListAccess.forCaller`), Elasticsearch (`ElasticRbacQueries`), OpenSearch (`OpenSearchRbacQueries`), and Fuseki (`ListAccess.forFuseki`) share one bounded Caffeine cache keyed by `(scope, serviceGen, policyGen, membershipGen, userId, roles, domains[id@fqn], teams, impersonatedBy)` (SQL omits `membershipGen` via `getForSql` because SQL resolves team membership via live `entity_relationship` subqueries). A cached pushdown plan expires no later than the `SubjectCache` policy entry and the `TeamPolicySnapshot` it was compiled from (capping Caffeine `Expiry` at `min(now + POLICIES_TTL, userStamp.expiresAt, teamStamp.expiresAt)`), is dropped as soon as either source entry is reloaded under a new revision, and is only stored if source stamps and generations remained unchanged across compilation. `SubjectCache` evicts local entries before bumping `policyGeneration()` / `membershipGeneration()`, and user team-membership changes propagate across pods via `CacheInvalidationPubSub.TYPE_TEAM_MEMBERSHIP`.
4. **Formal verification + executable soundness gate.** `specs/tla/rbac/` models the polarity/bound algebra (`PolicyPushdownBounds.tla`), RBAC topology semantics (`RbacAuthorizationModel.tla`), and non-atomic multi-pod cache invalidation (`RbacCacheConsistency.tla`), verified in backend CI via `./scripts/run_tla_check.sh` alongside `PolicyPushdownSoundnessTest` on the real Java classes.

## Consequences

- Adding a new `RuleEvaluator` `@Function` requires mapping it once in `ConditionTranslator` (`PolicyPushdownTest` fails otherwise) and rendering it in each `PolicyPushdown<Q>` implementation.
- Search, aggregations, Data Insights, SQL listings, and Fuseki all stay aligned on policy semantics, owning-team denies, impersonation, and cache invalidation.
- Changes to `SubjectCache` invalidation ordering, `PolicyPushdownCache` keys, or `RowFilterCompiler` bound lifting must keep both `specs/tla/rbac/` and `PolicyPushdownSoundnessTest` green.
