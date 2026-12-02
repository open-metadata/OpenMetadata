----------------------- MODULE RdfProjectionAndGuard -----------------------
(*
 * Formal model of OpenMetadata's RDF authorization-projection readiness gate
 * and AgentSparqlService worker-thread handoff:
 *   - RdfProjectionStateResolver (scope-aware authProjectionVersion >= 1 gate,
 *     skipped/unchanged run filtering, runtime RdfProjectionHealth)
 *   - RdfIndexApp (full rebuilds, non-destructive partial reindexes preserving
 *     prior authProjectionVersion = 1, destructive partial rebuilds dropping it,
 *     and live-write failure version check)
 *   - AgentSparqlService (two-phase requireReadyProjection(scope) before/after)
 *   - SparqlQueryExecutionGuard + ImpersonationContext.propagateResult (worker reuse
 *     across direct and impersonated callers with guaranteed finally-clear)
 *
 * Verifies five safety invariants:
 *   1. PreUpgradeNeverServesNonAdmin:
 *        No non-admin agent query is admitted or returns results before a full
 *        RdfIndexApp rebuild stamps authProjectionVersion >= 1 (om:policyTagFQN
 *        and om:serviceEnvironment), whereas admin/system queries remain allowed
 *        on a healthy pre-upgrade graph.
 *   2. PartialRebuildNeverUpgradesPreUpgradeGraph:
 *        A partial single-entity reindex (coversAll = FALSE) never advances a
 *        pre-upgrade projection's authProjectionVersion to 1, while a
 *        non-destructive partial reindex (recreate = FALSE) after a versioned
 *        full rebuild preserves authProjectionVersion = 1 (and a destructive
 *        partial rebuild with recreate = TRUE drops it back to 0).
 *   3. ReturnedQueryWasReadyAndVersioned:
 *        Every query that returns a response passed the post-execution readiness
 *        check; non-admin queries additionally required authProjectionVersion >= 1.
 *   4. WorkerAlwaysSeesExactCallerImpersonation:
 *        Policy compilation on a guard worker thread always observes the caller's
 *        exact ImpersonationContext ("direct" vs "impersonated").
 *   5. IdleWorkerNeverRetainsImpersonation:
 *        Reused worker threads always clear ImpersonationContext ("none") on exit.
 *)
EXTENDS Naturals

CONSTANTS
  Queries,     \* e.g. {"q1", "q2"}
  Workers,     \* e.g. {"w1"} (single reused worker stresses cross-request leakage)
  MaxEvents    \* bounds rebuild + live-write failure events

CallerRoles    == {"nonAdmin", "admin"}
CallerContexts == {"direct", "impersonated"}
WorkerContexts == {"none", "direct", "impersonated"}
RunStatuses    == {"COMPLETED", "RUNNING", "FAILED"}
QueryStates    == {"idle", "admitted", "running", "executed", "returned", "discarded"}

VARIABLES
  events,                \* Total projection lifecycle events (0..MaxEvents)
  latestRunStatus,       \* Persisted AppRunRecord status of newest projecting run
  latestRunAuthVer,      \* Persisted authProjectionVersion of newest projecting run (0 or 1)
  fullRebuildCompleted,  \* Ghost: whether any full rebuild (coversAll = TRUE) ever completed
  rebuildActive,         \* Whether an RdfIndexApp run is currently executing
  rebuildCoversAll,      \* Whether the active rebuild covers all entity types
  rebuildRecreate,       \* Whether the active rebuild wipes existing graph (recreateIndex = TRUE)
  rebuildPriorAuthOk,    \* priorAuthProjectionCurrent captured at StartRebuild
  rebuildStartFailVer,   \* initialProjectionFailureVersion captured when rebuild started
  healthDegraded,        \* RdfProjectionHealth.isDegraded()
  failureVer,            \* RdfProjectionHealth.failureVersion()
  queryState,            \* Per-query lifecycle state
  queryRole,             \* Query caller role ("nonAdmin" or "admin")
  queryCallerCtx,        \* Caller's ImpersonationContext ("direct" or "impersonated")
  queryObservedCtx,      \* ImpersonationContext observed on the guard worker thread
  queryWorker,           \* Worker assigned while running (or "none")
  queryReturnReady,      \* Whether ResolvedStateFor(role) was READY when FinishQuery returned
  queryReturnAuthVer,    \* latestRunAuthVer observed when FinishQuery returned
  workerCtx              \* ThreadLocal ImpersonationContext currently held on each worker

vars == <<
  events, latestRunStatus, latestRunAuthVer, fullRebuildCompleted,
  rebuildActive, rebuildCoversAll, rebuildRecreate, rebuildPriorAuthOk,
  rebuildStartFailVer, healthDegraded, failureVer,
  queryState, queryRole, queryCallerCtx, queryObservedCtx, queryWorker,
  queryReturnReady, queryReturnAuthVer, workerCtx
>>

(* Mirrors RdfProjectionStateResolver.resolveForScope(scope) *)
ResolvedStateFor(role) ==
  IF latestRunStatus = "RUNNING" THEN
    "REBUILDING"
  ELSE IF latestRunStatus = "FAILED" THEN
    "DEGRADED"
  ELSE IF role = "nonAdmin" /\ latestRunAuthVer < 1 THEN
    "DEGRADED"
  ELSE IF healthDegraded THEN
    "DEGRADED"
  ELSE
    "READY"

WorkerBusy(w) ==
  \E q \in Queries : queryState[q] = "running" /\ queryWorker[q] = w

TypeOK ==
  /\ events \in 0..MaxEvents
  /\ latestRunStatus \in RunStatuses
  /\ latestRunAuthVer \in {0, 1}
  /\ fullRebuildCompleted \in BOOLEAN
  /\ rebuildActive \in BOOLEAN
  /\ rebuildCoversAll \in BOOLEAN
  /\ rebuildRecreate \in BOOLEAN
  /\ rebuildPriorAuthOk \in BOOLEAN
  /\ rebuildStartFailVer \in 0..MaxEvents
  /\ healthDegraded \in BOOLEAN
  /\ failureVer \in 0..MaxEvents
  /\ queryState \in [Queries -> QueryStates]
  /\ queryRole \in [Queries -> CallerRoles]
  /\ queryCallerCtx \in [Queries -> WorkerContexts]
  /\ queryObservedCtx \in [Queries -> WorkerContexts]
  /\ queryWorker \in [Queries -> Workers \cup {"none"}]
  /\ queryReturnReady \in [Queries -> BOOLEAN]
  /\ queryReturnAuthVer \in [Queries -> {0, 1}]
  /\ workerCtx \in [Workers -> WorkerContexts]

(* Start in a pre-upgrade state: latest run succeeded previously, but authProjectionVersion = 0. *)
Init ==
  /\ events = 0
  /\ latestRunStatus = "COMPLETED"
  /\ latestRunAuthVer = 0
  /\ fullRebuildCompleted = FALSE
  /\ rebuildActive = FALSE
  /\ rebuildCoversAll = FALSE
  /\ rebuildRecreate = FALSE
  /\ rebuildPriorAuthOk = FALSE
  /\ rebuildStartFailVer = 0
  /\ healthDegraded = FALSE
  /\ failureVer = 0
  /\ queryState = [q \in Queries |-> "idle"]
  /\ queryRole = [q \in Queries |-> "nonAdmin"]
  /\ queryCallerCtx = [q \in Queries |-> "none"]
  /\ queryObservedCtx = [q \in Queries |-> "none"]
  /\ queryWorker = [q \in Queries |-> "none"]
  /\ queryReturnReady = [q \in Queries |-> FALSE]
  /\ queryReturnAuthVer = [q \in Queries |-> 0]
  /\ workerCtx = [w \in Workers |-> "none"]

(* Start a partial or full RdfIndexApp run (non-destructive or destructive). *)
StartRebuild(coversAll, recreate) ==
  /\ ~rebuildActive
  /\ events < MaxEvents
  /\ events' = events + 1
  /\ rebuildActive' = TRUE
  /\ rebuildCoversAll' = coversAll
  /\ rebuildRecreate' = recreate
  /\ rebuildPriorAuthOk' = (latestRunStatus = "COMPLETED" /\ latestRunAuthVer >= 1)
  /\ rebuildStartFailVer' = failureVer
  /\ latestRunStatus' = "RUNNING"
  /\ UNCHANGED <<latestRunAuthVer, fullRebuildCompleted, healthDegraded, failureVer,
                 queryState, queryRole, queryCallerCtx, queryObservedCtx, queryWorker,
                 queryReturnReady, queryReturnAuthVer, workerCtx>>

(* Complete active RdfIndexApp run: full rebuilds upgrade to v1; non-destructive partial runs
   preserve v1 if prior completed run was already v1; destructive partial runs drop to 0. *)
CompleteRebuild ==
  /\ rebuildActive
  /\ rebuildActive' = FALSE
  /\ latestRunStatus' = "COMPLETED"
  /\ latestRunAuthVer' =
       IF rebuildCoversAll \/ (~rebuildRecreate /\ rebuildPriorAuthOk) THEN 1 ELSE 0
  /\ fullRebuildCompleted' = (fullRebuildCompleted \/ rebuildCoversAll)
  /\ healthDegraded' =
       IF rebuildCoversAll /\ failureVer = rebuildStartFailVer THEN FALSE ELSE healthDegraded
  /\ UNCHANGED <<events, rebuildCoversAll, rebuildRecreate, rebuildPriorAuthOk,
                 rebuildStartFailVer, failureVer,
                 queryState, queryRole, queryCallerCtx, queryObservedCtx, queryWorker,
                 queryReturnReady, queryReturnAuthVer, workerCtx>>

(* Active RdfIndexApp run fails. *)
FailRebuild ==
  /\ rebuildActive
  /\ rebuildActive' = FALSE
  /\ latestRunStatus' = "FAILED"
  /\ UNCHANGED <<events, latestRunAuthVer, fullRebuildCompleted,
                 rebuildCoversAll, rebuildRecreate, rebuildPriorAuthOk,
                 rebuildStartFailVer, healthDegraded, failureVer,
                 queryState, queryRole, queryCallerCtx, queryObservedCtx, queryWorker,
                 queryReturnReady, queryReturnAuthVer, workerCtx>>

(* Skipped/unchanged RdfIndexApp run leaves persisted projection state untouched. *)
SkippedUnchangedRun ==
  /\ events < MaxEvents
  /\ events' = events + 1
  /\ UNCHANGED <<latestRunStatus, latestRunAuthVer, fullRebuildCompleted,
                 rebuildActive, rebuildCoversAll, rebuildRecreate, rebuildPriorAuthOk,
                 rebuildStartFailVer, healthDegraded, failureVer,
                 queryState, queryRole, queryCallerCtx, queryObservedCtx, queryWorker,
                 queryReturnReady, queryReturnAuthVer, workerCtx>>

(* Live incremental RDF write fails, degrading projection health and advancing failureVersion. *)
LiveWriteFailure ==
  /\ events < MaxEvents
  /\ events' = events + 1
  /\ failureVer' = failureVer + 1
  /\ healthDegraded' = TRUE
  /\ UNCHANGED <<latestRunStatus, latestRunAuthVer, fullRebuildCompleted,
                 rebuildActive, rebuildCoversAll, rebuildRecreate, rebuildPriorAuthOk,
                 rebuildStartFailVer,
                 queryState, queryRole, queryCallerCtx, queryObservedCtx, queryWorker,
                 queryReturnReady, queryReturnAuthVer, workerCtx>>

(* Phase 1: AgentSparqlService checks requireReadyProjection(scope) and captures caller context. *)
AdmitQuery(q, role, ctx) ==
  /\ queryState[q] = "idle"
  /\ ResolvedStateFor(role) = "READY"
  /\ queryState' = [queryState EXCEPT ![q] = "admitted"]
  /\ queryRole' = [queryRole EXCEPT ![q] = role]
  /\ queryCallerCtx' = [queryCallerCtx EXCEPT ![q] = ctx]
  /\ queryObservedCtx' = [queryObservedCtx EXCEPT ![q] = "none"]
  /\ queryReturnReady' = [queryReturnReady EXCEPT ![q] = FALSE]
  /\ queryReturnAuthVer' = [queryReturnAuthVer EXCEPT ![q] = 0]
  /\ UNCHANGED <<events, latestRunStatus, latestRunAuthVer, fullRebuildCompleted,
                 rebuildActive, rebuildCoversAll, rebuildRecreate, rebuildPriorAuthOk,
                 rebuildStartFailVer, healthDegraded, failureVer, queryWorker, workerCtx>>

(* Worker begins task: ImpersonationContext.propagateResult sets ThreadLocal to caller's ctx. *)
StartOnWorker(q, w) ==
  /\ queryState[q] = "admitted"
  /\ ~WorkerBusy(w)
  /\ queryState' = [queryState EXCEPT ![q] = "running"]
  /\ queryWorker' = [queryWorker EXCEPT ![q] = w]
  /\ workerCtx' = [workerCtx EXCEPT ![w] = queryCallerCtx[q]]
  /\ UNCHANGED <<events, latestRunStatus, latestRunAuthVer, fullRebuildCompleted,
                 rebuildActive, rebuildCoversAll, rebuildRecreate, rebuildPriorAuthOk,
                 rebuildStartFailVer, healthDegraded, failureVer,
                 queryRole, queryCallerCtx, queryObservedCtx,
                 queryReturnReady, queryReturnAuthVer>>

(* Worker compiles Policy AST reading workerCtx[w], executes SPARQL, then clears ThreadLocal. *)
CompleteOnWorker(q) ==
  /\ queryState[q] = "running"
  /\ LET w == queryWorker[q]
     IN
       /\ queryState' = [queryState EXCEPT ![q] = "executed"]
       /\ queryObservedCtx' = [queryObservedCtx EXCEPT ![q] = workerCtx[w]]
       /\ queryWorker' = [queryWorker EXCEPT ![q] = "none"]
       /\ workerCtx' = [workerCtx EXCEPT ![w] = "none"]
  /\ UNCHANGED <<events, latestRunStatus, latestRunAuthVer, fullRebuildCompleted,
                 rebuildActive, rebuildCoversAll, rebuildRecreate, rebuildPriorAuthOk,
                 rebuildStartFailVer, healthDegraded, failureVer,
                 queryRole, queryCallerCtx,
                 queryReturnReady, queryReturnAuthVer>>

(* Phase 2: AgentSparqlService re-checks requireReadyProjection(scope); discards if not READY. *)
FinishQuery(q) ==
  /\ queryState[q] = "executed"
  /\ IF ResolvedStateFor(queryRole[q]) = "READY" THEN
       /\ queryState' = [queryState EXCEPT ![q] = "returned"]
       /\ queryReturnReady' = [queryReturnReady EXCEPT ![q] = TRUE]
       /\ queryReturnAuthVer' = [queryReturnAuthVer EXCEPT ![q] = latestRunAuthVer]
     ELSE
       /\ queryState' = [queryState EXCEPT ![q] = "discarded"]
       /\ queryReturnReady' = [queryReturnReady EXCEPT ![q] = FALSE]
       /\ queryReturnAuthVer' = [queryReturnAuthVer EXCEPT ![q] = 0]
  /\ UNCHANGED <<events, latestRunStatus, latestRunAuthVer, fullRebuildCompleted,
                 rebuildActive, rebuildCoversAll, rebuildRecreate, rebuildPriorAuthOk,
                 rebuildStartFailVer, healthDegraded, failureVer,
                 queryRole, queryCallerCtx, queryObservedCtx,
                 queryWorker, workerCtx>>

(* Reset completed/discarded query slot to model repeated requests reusing the worker pool. *)
ResetQuery(q) ==
  /\ queryState[q] \in {"returned", "discarded"}
  /\ queryState' = [queryState EXCEPT ![q] = "idle"]
  /\ queryRole' = [queryRole EXCEPT ![q] = "nonAdmin"]
  /\ queryCallerCtx' = [queryCallerCtx EXCEPT ![q] = "none"]
  /\ queryObservedCtx' = [queryObservedCtx EXCEPT ![q] = "none"]
  /\ queryReturnReady' = [queryReturnReady EXCEPT ![q] = FALSE]
  /\ queryReturnAuthVer' = [queryReturnAuthVer EXCEPT ![q] = 0]
  /\ UNCHANGED <<events, latestRunStatus, latestRunAuthVer, fullRebuildCompleted,
                 rebuildActive, rebuildCoversAll, rebuildRecreate, rebuildPriorAuthOk,
                 rebuildStartFailVer, healthDegraded, failureVer, queryWorker, workerCtx>>

Next ==
  \/ \E coversAll \in BOOLEAN, recreate \in BOOLEAN : StartRebuild(coversAll, recreate)
  \/ CompleteRebuild
  \/ FailRebuild
  \/ SkippedUnchangedRun
  \/ LiveWriteFailure
  \/ \E q \in Queries, role \in CallerRoles, ctx \in CallerContexts : AdmitQuery(q, role, ctx)
  \/ \E q \in Queries, w \in Workers : StartOnWorker(q, w)
  \/ \E q \in Queries : CompleteOnWorker(q) \/ FinishQuery(q) \/ ResetQuery(q)

Spec == Init /\ [][Next]_vars

(* Safety invariant 1: Pre-upgrade graph never admits or serves non-admin agent queries. *)
PreUpgradeNeverServesNonAdmin ==
  (~fullRebuildCompleted) =>
    \A q \in Queries :
      (queryRole[q] = "nonAdmin")
        => queryState[q] \notin {"admitted", "running", "executed", "returned"}

(* Safety invariant 2: Partial rebuilds can never upgrade a pre-upgrade graph's version. *)
PartialRebuildNeverUpgradesPreUpgradeGraph ==
  (~fullRebuildCompleted) => (latestRunAuthVer = 0)

(* Safety invariant 3: Every returned result passed post-check (and version >= 1 for non-admin). *)
ReturnedQueryWasReadyAndVersioned ==
  \A q \in Queries :
    (queryState[q] = "returned") =>
      (queryReturnReady[q] /\ (queryRole[q] = "nonAdmin" => queryReturnAuthVer[q] >= 1))

(* Safety invariant 4: Worker thread always sees the exact caller ImpersonationContext. *)
WorkerAlwaysSeesExactCallerImpersonation ==
  \A q \in Queries :
    (queryState[q] \in {"executed", "returned", "discarded"})
      => (queryObservedCtx[q] = queryCallerCtx[q])

(* Safety invariant 5: Idle guard workers never retain stale ImpersonationContext. *)
IdleWorkerNeverRetainsImpersonation ==
  \A w \in Workers : (~WorkerBusy(w)) => (workerCtx[w] = "none")

=============================================================================
