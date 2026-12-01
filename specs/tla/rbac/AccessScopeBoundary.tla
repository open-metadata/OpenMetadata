------------------------ MODULE AccessScopeBoundary ------------------------
(*
 * Formal model of OpenMetadata's AccessScope + ScopedSearchClient + PrivateSearchFields
 * client read boundary shared across SearchClient (Elasticsearch/OpenSearch),
 * VectorIndexService (knn.filter), and RdfStorageInterface (Fuseki X-OpenMetadata-Policy-Ast).
 *
 * Models every combination of:
 *   - Caller scope:   "null", "nonAdmin", "bot", "admin", "system"
 *   - Engine backend: "es_os", "vector", "fuseki_plugin", "fuseki_stock", "custom_unsupported"
 *   - Target index:   "user", "ontology_concept", "disabled_column", "data_asset"
 *   - Private field reference location: "none", "query", "agg_tree"
 *   - Policy AST compilation outcome:   "match_ast", "match_none", "compile_null"
 *
 * Verifies seven fail-closed boundary invariants:
 *   1. NoNullScopeExecution:
 *        A null AccessScope never reaches query execution.
 *   2. NoUnfilteredNonAdminRead:
 *        Non-admin human and bot queries NEVER execute unfiltered on any backend.
 *   3. UnfilteredOnlyAdminOrSystem:
 *        Unfiltered execution occurs exclusively for explicit AccessScope.System or
 *        verified admin subjects.
 *   4. UnsupportedBackendRejectsNonAdmin:
 *        Backends without Policy AST pushdown reject non-admin/bot reads fail-closed.
 *   5. PrivateFieldRefAlwaysRefusedForNonAdminUser:
 *        Non-admin human callers naming a private field (email) in a query, filter,
 *        field/terms lookup, or nested SearchAggregation tree on a user-targeting index
 *        are always refused before delegation.
 *   6. NonAdminUserReadsExcludeEmail:
 *        Every non-rejected read (including top_hits aggregations) by a non-admin human
 *        on a user-targeting index carries "email" in _source.excludes.
 *   7. NonAdminOntologyConceptExcludesBoundAssets:
 *        Every non-rejected read by a non-admin (human or bot) on ontology_concept
 *        carries "boundAssets" in _source.excludes.
 *)
EXTENDS Naturals

Scopes        == {"null", "nonAdmin", "bot", "admin", "system"}
Backends      == {"es_os", "vector", "fuseki_plugin", "fuseki_stock", "custom_unsupported"}
Targets       == {"user", "ontology_concept", "disabled_column", "data_asset"}
PrivateRefs   == {"none", "query", "agg_tree"}
AstOutcomes   == {"match_ast", "match_none", "compile_null"}
ExecModes     == {"rejected", "empty_disabled", "filtered_ast", "filtered_match_none", "unfiltered"}
ExcludeFields == {"email", "boundAssets"}

BackendSupportsPolicyPushdown(b) ==
  b \in {"es_os", "vector", "fuseki_plugin"}

IsNonAdminUser(s) ==
  s \in {"nonAdmin", "bot"}

ReadsPrivateFields(s) ==
  s \in {"bot", "admin", "system"}

MatchesPrivateFields(s, t) ==
  ReadsPrivateFields(s) \/ t # "user"

(* Mirrors PrivateSearchFields.sourceExcludes(subject, index, null) *)
SourceExcludes(s, t) ==
  (IF ~MatchesPrivateFields(s, t) THEN {"email"} ELSE {})
  \cup
  (IF IsNonAdminUser(s) /\ t = "ontology_concept" THEN {"boundAssets"} ELSE {})

(* Client boundary dispatch matching AccessScope + ScopedSearchClient + PrivateSearchFields *)
Dispatch(scope, backend, target, privateRef, astOutcome) ==
  IF scope = "null" THEN
    "rejected"
  ELSE IF ~MatchesPrivateFields(scope, target) /\ privateRef # "none" THEN
    (* PrivateSearchFields.refuseReferences runs before disabled-index check and delegation *)
    "rejected"
  ELSE IF backend = "es_os" /\ target = "disabled_column" THEN
    (* SearchRepository.forScope short-circuits disabled column index to empty response *)
    "empty_disabled"
  ELSE IF scope = "system" \/ scope = "admin" THEN
    "unfiltered"
  ELSE (* scope \in {"nonAdmin", "bot"} *)
    IF ~BackendSupportsPolicyPushdown(backend) THEN
      "rejected"
    ELSE IF astOutcome = "match_ast" THEN
      "filtered_ast"
    ELSE
      (* Both "match_none" and unexpected "compile_null" fail closed to match_none *)
      "filtered_match_none"

VARIABLES
  scope,
  backend,
  target,
  privateRef,
  astOutcome,
  execMode,
  excludes

vars == <<scope, backend, target, privateRef, astOutcome, execMode, excludes>>

TypeOK ==
  /\ scope \in Scopes
  /\ backend \in Backends
  /\ target \in Targets
  /\ privateRef \in PrivateRefs
  /\ astOutcome \in AstOutcomes
  /\ execMode \in ExecModes
  /\ excludes \subseteq ExcludeFields

Init ==
  /\ scope \in Scopes
  /\ backend \in Backends
  /\ target \in Targets
  /\ privateRef \in PrivateRefs
  /\ astOutcome \in AstOutcomes
  /\ execMode = Dispatch(scope, backend, target, privateRef, astOutcome)
  /\ excludes = IF execMode \in {"rejected", "empty_disabled"}
                THEN {}
                ELSE SourceExcludes(scope, target)

Next ==
  /\ scope' \in Scopes
  /\ backend' \in Backends
  /\ target' \in Targets
  /\ privateRef' \in PrivateRefs
  /\ astOutcome' \in AstOutcomes
  /\ execMode' = Dispatch(scope', backend', target', privateRef', astOutcome')
  /\ excludes' = IF execMode' \in {"rejected", "empty_disabled"}
                 THEN {}
                 ELSE SourceExcludes(scope', target')

Spec == Init /\ [][Next]_vars

(* Safety invariant 1: Null scope is always rejected fail-closed. *)
NoNullScopeExecution ==
  (scope = "null") => (execMode = "rejected")

(* Safety invariant 2: Non-admin (human or bot) queries NEVER run unfiltered on any backend. *)
NoUnfilteredNonAdminRead ==
  IsNonAdminUser(scope) => (execMode # "unfiltered")

(* Safety invariant 3: Only admin or explicit system scope may run unfiltered. *)
UnfilteredOnlyAdminOrSystem ==
  (execMode = "unfiltered") => (scope \in {"admin", "system"})

(* Safety invariant 4: Unsupported backends reject non-admin user queries fail-closed. *)
UnsupportedBackendRejectsNonAdmin ==
  (IsNonAdminUser(scope) /\ ~BackendSupportsPolicyPushdown(backend))
    => (execMode = "rejected")

(* Safety invariant 5: Private field references in queries or nested aggregation trees are refused. *)
PrivateFieldRefAlwaysRefusedForNonAdminUser ==
  (scope = "nonAdmin" /\ target = "user" /\ privateRef # "none")
    => (execMode = "rejected")

(* Safety invariant 6: Non-admin user reads (search & top_hits) always exclude email. *)
NonAdminUserReadsExcludeEmail ==
  (scope = "nonAdmin" /\ target = "user" /\ execMode \notin {"rejected", "empty_disabled"})
    => ("email" \in excludes)

(* Safety invariant 7: Non-admin reads on ontology_concept always exclude boundAssets. *)
NonAdminOntologyConceptExcludesBoundAssets ==
  (IsNonAdminUser(scope) /\ target = "ontology_concept" /\ execMode \notin {"rejected", "empty_disabled"})
    => ("boundAssets" \in excludes)

=============================================================================
