------------------------ MODULE AccessScopeBoundary ------------------------
(*
 * Formal model of OpenMetadata's AccessScope client read boundary shared across
 * SearchClient (Elasticsearch/OpenSearch), VectorIndexService (knn.filter), and
 * RdfStorageInterface (Fuseki X-OpenMetadata-Policy-Ast).
 *
 * Models every combination of:
 *   - Caller scope:   "null", "nonAdmin", "admin", "system"
 *   - Engine backend: "es_os", "vector", "fuseki_plugin", "fuseki_stock", "custom_unsupported"
 *   - Policy AST compilation outcome: "match_ast", "match_none", "compile_null"
 *
 * Verifies three fail-closed boundary invariants:
 *   1. NoNullScopeExecution:       A null AccessScope never reaches query execution.
 *   2. NoUnfilteredNonAdminRead:   A non-admin user query NEVER executes unfiltered on any
 *                                  backend — it either executes with a Policy AST / MatchNone
 *                                  filter or is rejected before reaching the store.
 *   3. UnfilteredOnlyAdminOrSystem: Unfiltered execution occurs exclusively for explicit
 *                                   AccessScope.System or verified admin subjects.
 *)
EXTENDS Naturals

Scopes   == {"null", "nonAdmin", "admin", "system"}
Backends == {"es_os", "vector", "fuseki_plugin", "fuseki_stock", "custom_unsupported"}
AstOutcomes == {"match_ast", "match_none", "compile_null"}
ExecModes == {"rejected", "filtered_ast", "filtered_match_none", "unfiltered"}

BackendSupportsPolicyPushdown(b) ==
  b \in {"es_os", "vector", "fuseki_plugin"}

(* Client boundary dispatch matching AccessScope + SearchClient + RdfStorageInterface *)
Dispatch(scope, backend, astOutcome) ==
  IF scope = "null" THEN
    "rejected"
  ELSE IF scope = "system" \/ scope = "admin" THEN
    "unfiltered"
  ELSE (* scope = "nonAdmin" *)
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
  astOutcome,
  execMode

vars == <<scope, backend, astOutcome, execMode>>

TypeOK ==
  /\ scope \in Scopes
  /\ backend \in Backends
  /\ astOutcome \in AstOutcomes
  /\ execMode \in ExecModes

Init ==
  /\ scope \in Scopes
  /\ backend \in Backends
  /\ astOutcome \in AstOutcomes
  /\ execMode = Dispatch(scope, backend, astOutcome)

Next ==
  /\ scope' \in Scopes
  /\ backend' \in Backends
  /\ astOutcome' \in AstOutcomes
  /\ execMode' = Dispatch(scope', backend', astOutcome')

Spec == Init /\ [][Next]_vars

(* Safety invariant 1: Null scope is always rejected fail-closed. *)
NoNullScopeExecution ==
  (scope = "null") => (execMode = "rejected")

(* Safety invariant 2: Non-admin user queries NEVER run unfiltered on any backend. *)
NoUnfilteredNonAdminRead ==
  (scope = "nonAdmin") => (execMode # "unfiltered")

(* Safety invariant 3: Only admin or explicit system scope may run unfiltered. *)
UnfilteredOnlyAdminOrSystem ==
  (execMode = "unfiltered") => (scope \in {"admin", "system"})

(* Safety invariant 4: Unsupported backends reject non-admin user queries fail-closed. *)
UnsupportedBackendRejectsNonAdmin ==
  (scope = "nonAdmin" /\ ~BackendSupportsPolicyPushdown(backend)) => (execMode = "rejected")

=============================================================================
