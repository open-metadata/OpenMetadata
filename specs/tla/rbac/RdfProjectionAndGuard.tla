----------------------- MODULE RdfProjectionAndGuard -----------------------
(*
 * Formal model of OpenMetadata's RDF authorization-projection readiness gate
 * and AgentSparqlService worker-thread handoff:
 *   - RdfProjectionStateResolver (persisted authProjectionVersion >= 1 gate,
 *     skipped/unchanged run filtering, runtime RdfProjectionHealth)
 *   - RdfIndexApp (partial vs. full entity rebuilds, live-write failure version check)
 *   - AgentSparqlService (two-phase requireReadyProjection before and after execution)
 *   - SparqlQueryExecutionGuard + ImpersonationContext.propagateResult (worker reuse
 *     across direct and impersonated callers with guaranteed finally-clear)
 *
 * Verifies five safety invariants:
 *   1. PreUpgradeNeverServesNonAdmin:
 *        No non-admin agent query is admitted or returns results before a full
 *        RdfIndexApp rebuild stamps authProjectionVersion >= 1 (om:policyTagFQN).
 *   2. PartialRebuildNeverUpgradesPreUpgradeGraph:
 *        A partial single-entity reindex (coversAll = FALSE) never advances a
 *        pre-upgrade projection's authProjectionVersion to 1.
 *   3. ReturnedQueryWasReadyAndVersioned:
 *        Every query that returns a response passed the post-execution readiness
 *        check with authProjectionVersion >= 1 and non-degraded projection health.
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
  rebuildStartFailVer,   \* initialProjectionFailureVersion captured when rebuild started
  healthDegraded,        \* RdfProjectionHealth.isDegraded()
  failureVer,            \* RdfProjectionHealth.failureVersion()
  queryState,            \* Per-query lifecycle state
  queryCallerCtx,        \* Caller's ImpersonationContext ("direct" or "impersonated")
  queryObservedCtx,      \* ImpersonationContext observed on the guard worker thread
  queryWorker,           \* Worker assigned while running (or "none")
  queryReturnReady,      \* Whether ResolvedState was READY when FinishQuery returned
  queryReturnAuthVer,    \* latestRunAuthVer observed when FinishQuery returned
  workerCtx              \* ThreadLocal ImpersonationContext currently held on each worker

vars == <<
  events, latestRunStatus, latestRunAuthVer, fullRebuildCompleted,
  rebuildActive, rebuildCoversAll, rebuildStartFailVer, healthDegraded, failureVer,
  queryState, queryCallerCtx, queryObservedCtx, queryWorker,
  queryReturnReady, queryReturnAuthVer, workerCtx
>>

(* Mirrors RdfProjectionStateResolver.resolve() *)
ResolvedState ==
  IF latestRunStatus = "RUNNING" THEN
    "REBUILDING"
  ELSE IF latestRunStatus = "FAILED" THEN
    "DEGRADED"
  ELSE IF latestRunAuthVer < 1 THEN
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
  /\ rebuildStartFailVer \in 0..MaxEvents
  /\ healthDegraded \in BOOLEAN
  /\ failureVer \in 0..MaxEvents
  /\ queryState \in [Queries -> QueryStates]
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
  /\ rebuildStartFailVer = 0
  /\ healthDegraded = FALSE
  /\ failureVer = 0
  /\ queryState = [q \in Queries |-> "idle"]
  /\ queryCallerCtx = [q \in Queries |-> "none"]
  /\ queryObservedCtx = [q \in Queries |-> "none"]
  /\ queryWorker = [q \in Queries |-> "none"]
  /\ queryReturnReady = [q \in Queries |-> FALSE]
  /\ queryReturnAuthVer = [q \in Queries |-> 0]
  /\ workerCtx = [w \in Workers |-> "none"]

(* Start a partial (coversAll = FALSE) or full (coversAll = TRUE) RdfIndexApp run. *)
StartRebuild(coversAll) ==
  /\ ~rebuildActive
  /\ events < MaxEvents
  /\ events' = events + 1
  /\ rebuildActive' = TRUE
  /\ rebuildCoversAll' = coversAll
  /\ rebuildStartFailVer' = failureVer
  /\ latestRunStatus' = "RUNNING"
  /\ UNCHANGED <<latestRunAuthVer, fullRebuildCompleted, healthDegraded, failureVer,
                 queryState, queryCallerCtx, queryObservedCtx, queryWorker,
                 queryReturnReady, queryReturnAuthVer, workerCtx>>

(* Complete active RdfIndexApp run: only full rebuilds stamp authProjectionVersion = 1. *)
CompleteRebuild ==
  /\ rebuildActive
  /\ rebuildActive' = FALSE
  /\ latestRunStatus' = "COMPLETED"
  /\ latestRunAuthVer' = IF rebuildCoversAll THEN 1 ELSE 0
  /\ fullRebuildCompleted' = (fullRebuildCompleted \/ rebuildCoversAll)
  /\ healthDegraded' =
       IF rebuildCoversAll /\ failureVer = rebuildStartFailVer THEN FALSE ELSE healthDegraded
  /\ UNCHANGED <<events, rebuildCoversAll, rebuildStartFailVer, failureVer,
                 queryState, queryCallerCtx, queryObservedCtx, queryWorker,
                 queryReturnReady, queryReturnAuthVer, workerCtx>>

(* Active RdfIndexApp run fails. *)
FailRebuild ==
  /\ rebuildActive
  /\ rebuildActive' = FALSE
  /\ latestRunStatus' = "FAILED"
  /\ UNCHANGED <<events, latestRunAuthVer, fullRebuildCompleted,
                 rebuildCoversAll, rebuildStartFailVer, healthDegraded, failureVer,
                 queryState, queryCallerCtx, queryObservedCtx, queryWorker,
                 queryReturnReady, queryReturnAuthVer, workerCtx>>

(* Skipped/unchanged RdfIndexApp run leaves persisted projection state untouched. *)
SkippedUnchangedRun ==
  /\ events < MaxEvents
  /\ events' = events + 1
  /\ UNCHANGED <<latestRunStatus, latestRunAuthVer, fullRebuildCompleted,
                 rebuildActive, rebuildCoversAll, rebuildStartFailVer,
                 healthDegraded, failureVer,
                 queryState, queryCallerCtx, queryObservedCtx, queryWorker,
                 queryReturnReady, queryReturnAuthVer, workerCtx>>

(* Live incremental RDF write fails, degrading projection health and advancing failureVersion. *)
LiveWriteFailure ==
  /\ events < MaxEvents
  /\ events' = events + 1
  /\ failureVer' = failureVer + 1
  /\ healthDegraded' = TRUE
  /\ UNCHANGED <<latestRunStatus, latestRunAuthVer, fullRebuildCompleted,
                 rebuildActive, rebuildCoversAll, rebuildStartFailVer,
                 queryState, queryCallerCtx, queryObservedCtx, queryWorker,
                 queryReturnReady, queryReturnAuthVer, workerCtx>>

(* Phase 1: AgentSparqlService checks requireReadyProjection() and captures caller context. *)
AdmitQuery(q, ctx) ==
  /\ queryState[q] = "idle"
  /\ ResolvedState = "READY"
  /\ queryState' = [queryState EXCEPT ![q] = "admitted"]
  /\ queryCallerCtx' = [queryCallerCtx EXCEPT ![q] = ctx]
  /\ queryObservedCtx' = [queryObservedCtx EXCEPT ![q] = "none"]
  /\ queryReturnReady' = [queryReturnReady EXCEPT ![q] = FALSE]
  /\ queryReturnAuthVer' = [queryReturnAuthVer EXCEPT ![q] = 0]
  /\ UNCHANGED <<events, latestRunStatus, latestRunAuthVer, fullRebuildCompleted,
                 rebuildActive, rebuildCoversAll, rebuildStartFailVer,
                 healthDegraded, failureVer, queryWorker, workerCtx>>

(* Worker begins task: ImpersonationContext.propagateResult sets ThreadLocal to caller's ctx. *)
StartOnWorker(q, w) ==
  /\ queryState[q] = "admitted"
  /\ ~WorkerBusy(w)
  /\ queryState' = [queryState EXCEPT ![q] = "running"]
  /\ queryWorker' = [queryWorker EXCEPT ![q] = w]
  /\ workerCtx' = [workerCtx EXCEPT ![w] = queryCallerCtx[q]]
  /\ UNCHANGED <<events, latestRunStatus, latestRunAuthVer, fullRebuildCompleted,
                 rebuildActive, rebuildCoversAll, rebuildStartFailVer,
                 healthDegraded, failureVer, queryCallerCtx, queryObservedCtx,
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
                 rebuildActive, rebuildCoversAll, rebuildStartFailVer,
                 healthDegraded, failureVer, queryCallerCtx,
                 queryReturnReady, queryReturnAuthVer>>

(* Phase 2: AgentSparqlService re-checks requireReadyProjection(); discards if not READY. *)
FinishQuery(q) ==
  /\ queryState[q] = "executed"
  /\ IF ResolvedState = "READY" THEN
       /\ queryState' = [queryState EXCEPT ![q] = "returned"]
       /\ queryReturnReady' = [queryReturnReady EXCEPT ![q] = TRUE]
       /\ queryReturnAuthVer' = [queryReturnAuthVer EXCEPT ![q] = latestRunAuthVer]
     ELSE
       /\ queryState' = [queryState EXCEPT ![q] = "discarded"]
       /\ queryReturnReady' = [queryReturnReady EXCEPT ![q] = FALSE]
       /\ queryReturnAuthVer' = [queryReturnAuthVer EXCEPT ![q] = 0]
  /\ UNCHANGED <<events, latestRunStatus, latestRunAuthVer, fullRebuildCompleted,
                 rebuildActive, rebuildCoversAll, rebuildStartFailVer,
                 healthDegraded, failureVer, queryCallerCtx, queryObservedCtx,
                 queryWorker, workerCtx>>

(* Reset completed/discarded query slot to model repeated requests reusing the worker pool. *)
ResetQuery(q) ==
  /\ queryState[q] \in {"returned", "discarded"}
  /\ queryState' = [queryState EXCEPT ![q] = "idle"]
  /\ queryCallerCtx' = [queryCallerCtx EXCEPT ![q] = "none"]
  /\ queryObservedCtx' = [queryObservedCtx EXCEPT ![q] = "none"]
  /\ queryReturnReady' = [queryReturnReady EXCEPT ![q] = FALSE]
  /\ queryReturnAuthVer' = [queryReturnAuthVer EXCEPT ![q] = 0]
  /\ UNCHANGED <<events, latestRunStatus, latestRunAuthVer, fullRebuildCompleted,
                 rebuildActive, rebuildCoversAll, rebuildStartFailVer,
                 healthDegraded, failureVer, queryWorker, workerCtx>>

Next ==
  \/ \E coversAll \in BOOLEAN : StartRebuild(coversAll)
  \/ CompleteRebuild
  \/ FailRebuild
  \/ SkippedUnchangedRun
  \/ LiveWriteFailure
  \/ \E q \in Queries, ctx \in CallerContexts : AdmitQuery(q, ctx)
  \/ \E q \in Queries, w \in Workers : StartOnWorker(q, w)
  \/ \E q \in Queries : CompleteOnWorker(q) \/ FinishQuery(q) \/ ResetQuery(q)

Spec == Init /\ [][Next]_vars

(* Safety invariant 1: Pre-upgrade graph never admits or serves non-admin agent queries. *)
PreUpgradeNeverServesNonAdmin ==
  (~fullRebuildCompleted) =>
    \A q \in Queries : queryState[q] \notin {"admitted", "running", "executed", "returned"}

(* Safety invariant 2: Partial rebuilds can never upgrade a pre-upgrade graph's version. *)
PartialRebuildNeverUpgradesPreUpgradeGraph ==
  (~fullRebuildCompleted) => (latestRunAuthVer = 0)

(* Safety invariant 3: Every returned result passed post-check with READY + version >= 1. *)
ReturnedQueryWasReadyAndVersioned ==
  \A q \in Queries :
    (queryState[q] = "returned") => (queryReturnReady[q] /\ queryReturnAuthVer[q] >= 1)

(* Safety invariant 4: Worker thread always sees the exact caller ImpersonationContext. *)
WorkerAlwaysSeesExactCallerImpersonation ==
  \A q \in Queries :
    (queryState[q] \in {"executed", "returned", "discarded"})
      => (queryObservedCtx[q] = queryCallerCtx[q])

(* Safety invariant 5: Idle guard workers never retain stale ImpersonationContext. *)
IdleWorkerNeverRetainsImpersonation ==
  \A w \in Workers : (~WorkerBusy(w)) => (workerCtx[w] = "none")

=============================================================================
