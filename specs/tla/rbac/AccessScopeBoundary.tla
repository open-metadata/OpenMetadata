------------------------ MODULE AccessScopeBoundary ------------------------
(*
 * Formal model of OpenMetadata's Search AccessScope + ScopedSearchClient +
 * PrivateSearchFields read boundary (Elasticsearch / OpenSearch and custom
 * unsupported SearchClient backends).
 *
 * Scope note: Vector and RDF/Fuseki pushdowns are modeled in their own PRs /
 * specs (RdfProjectionAndGuard.tla, FusekiAuthIndexMvcc.tla) rather than here.
 *
 * Models every combination of:
 *   - Caller identity:       "null", "nonAdmin", "bot", "admin", "system"
 *   - Impersonated user:     "none", "nonAdmin", "admin" (validated bot impersonation)
 *   - Search backend:        "es_os", "custom_unsupported"
 *   - Target index:          "user", "ontology_concept", "disabled_column", "data_asset"
 *   - Read operation class:  "search", "aggregation", "di_chart"
 *   - Query / filter kind:   "none", "unqualified_text", "explicit_private_ref"
 *   - Search setting:        accessControlEnabled \in BOOLEAN (SearchUtils.isAccessControlEnabled())
 *   - Policy AST outcome:    "match_ast", "match_none", "compile_null"
 *
 * Verifies ten boundary invariants:
 *   1. NoNullScopeExecution:
 *        A null AccessScope never reaches query execution.
 *   2. ImpersonatedNonAdminNeverRetainsBotPrivilege:
 *        A bot impersonating a non-admin human resolves to "nonAdmin" and never
 *        retains the bot's private-field exemption.
 *   3. NoUnfilteredNonAdminReadWhenAclEnabled:
 *        When "Enable Roles & Policies in Search" (accessControlEnabled) is ON,
 *        non-admin human and bot queries NEVER execute unfiltered on any backend.
 *   4. UnfilteredOnlyAdminOrSystemWhenAclEnabled:
 *        When accessControlEnabled is ON, unfiltered execution occurs exclusively
 *        for explicit AccessScope.System or verified admin subjects.
 *   5. UnsupportedBackendRejectsNonAdmin:
 *        Custom backends without policy support ALWAYS reject non-admin/bot reads
 *        fail-closed (HTTP 503), regardless of accessControlEnabled.
 *   6. PrivateFieldRefAlwaysRefusedForNonAdminUser:
 *        Non-admin human callers (including a bot impersonating a non-admin human)
 *        naming a private field (email) in a search/field/pagination query,
 *        aggregation tree, or live Data Insight chart targeting user documents
 *        are ALWAYS refused before delegation, even when accessControlEnabled is OFF.
 *   7. UnqualifiedTextNeverMatchesPrivateFields:
 *        Unqualified free-text queries/filters on user-targeting indexes for
 *        non-admin humans NEVER expand across all fields (including email): they
 *        either restrict execution to permitted non-private fields (plainTextQuery)
 *        or are refused before execution.
 *   8. DiChartUnqualifiedQueryRefusedForNonAdminUser:
 *        Unqualified formula q= queries in live Data Insight charts targeting
 *        user documents are ALWAYS refused for non-admin humans.
 *   9. NonAdminUserReadsExcludeEmail:
 *        Every non-rejected read (including top_hits aggregations) by a non-admin
 *        human on a user-targeting index ALWAYS carries "email" in _source.excludes,
 *        even when accessControlEnabled is OFF.
 *  10. NonAdminOntologyConceptExcludesBoundAssets:
 *        Every non-rejected read by a non-admin (human or bot) on ontology_concept
 *        ALWAYS carries "boundAssets" in _source.excludes, even when
 *        accessControlEnabled is OFF.
 *)
EXTENDS Naturals

Scopes            == {"null", "nonAdmin", "bot", "admin", "system"}
ImpersonatedUsers == {"none", "nonAdmin", "admin"}
Backends          == {"es_os", "custom_unsupported"}
Targets           == {"user", "ontology_concept", "disabled_column", "data_asset"}
Operations        == {"search", "aggregation", "di_chart"}
QueryKinds        == {"none", "unqualified_text", "explicit_private_ref"}
AstOutcomes       == {"match_ast", "match_none", "compile_null"}
ExecModes         == {"rejected", "empty_disabled", "filtered_ast", "filtered_match_none", "unfiltered"}
FieldScopes       == {"none", "all_fields", "permitted_only"}
ExcludeFields     == {"email", "boundAssets"}

(* Mirrors AccessScope.forSecurityContext: validated bot impersonation resolves
   to the impersonated human user, never retaining bot privileges. *)
ResolveScope(caller, impersonated) ==
  IF caller = "bot" /\ impersonated # "none" THEN impersonated ELSE caller

BackendSupportsPolicyPushdown(b) ==
  b = "es_os"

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

(* Client boundary dispatch matching AccessScope + ScopedSearchClient + PrivateSearchFields
   + SearchUtils.shouldApplyRbacConditions *)
Dispatch(scope, backend, target, op, qKind, aclEnabled, astOutcome) ==
  IF scope = "null" THEN
    "rejected"
  ELSE IF ~MatchesPrivateFields(scope, target)
          /\ (qKind = "explicit_private_ref"
              \/ (op = "di_chart" /\ qKind = "unqualified_text")) THEN
    (* PrivateSearchFields.refuseReferences runs before disabled-index check and delegation,
       independently of accessControlEnabled. Live DI formula q= on user index is refused. *)
    "rejected"
  ELSE IF target = "disabled_column" THEN
    (* ScopedSearchClient uniformly short-circuits disabled column index to empty response *)
    "empty_disabled"
  ELSE IF scope = "system" \/ scope = "admin" THEN
    "unfiltered"
  ELSE (* scope \in {"nonAdmin", "bot"} *)
    IF ~BackendSupportsPolicyPushdown(backend) THEN
      "rejected"
    ELSE IF ~aclEnabled THEN
      (* SearchUtils.isAccessControlEnabled() is OFF: RBAC clause skipped, while
         PrivateSearchFields + audit-report + memory visibility still apply *)
      "unfiltered"
    ELSE IF astOutcome = "match_ast" THEN
      "filtered_ast"
    ELSE
      (* Both "match_none" and unexpected "compile_null" fail closed to match_none *)
      "filtered_match_none"

(* Mirrors plainTextQuery(...) in search & aggregation managers *)
QueryFieldScope(scope, target, qKind, mode) ==
  IF mode \in {"rejected", "empty_disabled"} \/ qKind = "none" THEN
    "none"
  ELSE IF ~MatchesPrivateFields(scope, target) THEN
    "permitted_only"
  ELSE
    "all_fields"

VARIABLES
  caller,
  impersonated,
  scope,
  backend,
  target,
  operation,
  queryKind,
  accessControlEnabled,
  astOutcome,
  execMode,
  fieldScope,
  excludes

vars == <<
  caller, impersonated, scope, backend, target, operation, queryKind,
  accessControlEnabled, astOutcome, execMode, fieldScope, excludes
>>

TypeOK ==
  /\ caller \in Scopes
  /\ impersonated \in ImpersonatedUsers
  /\ (caller = "bot" \/ impersonated = "none")
  /\ scope \in Scopes
  /\ backend \in Backends
  /\ target \in Targets
  /\ operation \in Operations
  /\ queryKind \in QueryKinds
  /\ accessControlEnabled \in BOOLEAN
  /\ astOutcome \in AstOutcomes
  /\ execMode \in ExecModes
  /\ fieldScope \in FieldScopes
  /\ excludes \subseteq ExcludeFields

Init ==
  /\ caller \in Scopes
  /\ impersonated \in ImpersonatedUsers
  /\ (caller = "bot" \/ impersonated = "none")
  /\ scope = ResolveScope(caller, impersonated)
  /\ backend \in Backends
  /\ target \in Targets
  /\ operation \in Operations
  /\ queryKind \in QueryKinds
  /\ accessControlEnabled \in BOOLEAN
  /\ astOutcome \in AstOutcomes
  /\ execMode = Dispatch(scope, backend, target, operation, queryKind, accessControlEnabled, astOutcome)
  /\ fieldScope = QueryFieldScope(scope, target, queryKind, execMode)
  /\ excludes = IF execMode \in {"rejected", "empty_disabled"}
                THEN {}
                ELSE SourceExcludes(scope, target)

Next ==
  /\ caller' \in Scopes
  /\ impersonated' \in ImpersonatedUsers
  /\ (caller' = "bot" \/ impersonated' = "none")
  /\ scope' = ResolveScope(caller', impersonated')
  /\ backend' \in Backends
  /\ target' \in Targets
  /\ operation' \in Operations
  /\ queryKind' \in QueryKinds
  /\ accessControlEnabled' \in BOOLEAN
  /\ astOutcome' \in AstOutcomes
  /\ execMode' = Dispatch(
       scope', backend', target', operation', queryKind', accessControlEnabled', astOutcome')
  /\ fieldScope' = QueryFieldScope(scope', target', queryKind', execMode')
  /\ excludes' = IF execMode' \in {"rejected", "empty_disabled"}
                 THEN {}
                 ELSE SourceExcludes(scope', target')

Spec == Init /\ [][Next]_vars

(* Safety invariant 1: Null scope is always rejected fail-closed. *)
NoNullScopeExecution ==
  (scope = "null") => (execMode = "rejected")

(* Safety invariant 2: A bot impersonating a non-admin human never retains bot privileges. *)
ImpersonatedNonAdminNeverRetainsBotPrivilege ==
  (caller = "bot" /\ impersonated = "nonAdmin")
    => (scope = "nonAdmin" /\ ~ReadsPrivateFields(scope))

(* Safety invariant 3: When search access control is enabled, non-admin reads never run unfiltered. *)
NoUnfilteredNonAdminReadWhenAclEnabled ==
  (accessControlEnabled /\ IsNonAdminUser(scope)) => (execMode # "unfiltered")

(* Safety invariant 4: When search access control is enabled, only admin or system runs unfiltered. *)
UnfilteredOnlyAdminOrSystemWhenAclEnabled ==
  (accessControlEnabled /\ execMode = "unfiltered") => (scope \in {"admin", "system"})

(* Safety invariant 5: Unsupported backends reject non-admin user queries fail-closed unconditionally. *)
UnsupportedBackendRejectsNonAdmin ==
  (IsNonAdminUser(scope) /\ ~BackendSupportsPolicyPushdown(backend))
    => (execMode = "rejected" \/ execMode = "empty_disabled")

(* Safety invariant 6: Explicit private field references in search, agg trees, or DI charts are refused. *)
PrivateFieldRefAlwaysRefusedForNonAdminUser ==
  (scope = "nonAdmin" /\ target = "user" /\ queryKind = "explicit_private_ref")
    => (execMode = "rejected")

(* Safety invariant 7: Unqualified free-text queries/filters never expand across private fields. *)
UnqualifiedTextNeverMatchesPrivateFields ==
  (scope = "nonAdmin" /\ target = "user" /\ queryKind = "unqualified_text")
    => (execMode \in {"rejected", "empty_disabled"} \/ fieldScope = "permitted_only")

(* Safety invariant 8: Live DI chart unqualified q= queries targeting user docs are refused. *)
DiChartUnqualifiedQueryRefusedForNonAdminUser ==
  (scope = "nonAdmin" /\ target = "user" /\ operation = "di_chart" /\ queryKind = "unqualified_text")
    => (execMode = "rejected")

(* Safety invariant 9: Non-admin user reads (search & top_hits) always exclude email. *)
NonAdminUserReadsExcludeEmail ==
  (scope = "nonAdmin" /\ target = "user" /\ execMode \notin {"rejected", "empty_disabled"})
    => ("email" \in excludes)

(* Safety invariant 10: Non-admin reads on ontology_concept always exclude boundAssets. *)
NonAdminOntologyConceptExcludesBoundAssets ==
  (IsNonAdminUser(scope) /\ target = "ontology_concept" /\ execMode \notin {"rejected", "empty_disabled"})
    => ("boundAssets" \in excludes)

=============================================================================
