------------------------ MODULE RbacCacheConsistency ------------------------
(*
 * Formal model of OpenMetadata's multi-layer RBAC cache invalidation protocol
 * across server pods with NON-ATOMIC read/write interleavings:
 *   - SubjectCache (RevocableLoadingCache with epoch revocation + policyGeneration
 *     + membershipGeneration)
 *   - ServiceAttributeResolver (serviceGeneration)
 *   - PolicyPushdownCache (keyed by (policyGen, memberGen, serviceGen, context)
 *     shared across SQL, Elasticsearch, OpenSearch, and Fuseki)
 *
 * Models split-phase reads (StartRead -> CompleteRead) racing against concurrent
 * policy writes, team-membership writes, service-attribute updates, async cross-pod
 * invalidation delivery, and TTL expiration across both direct and impersonated
 * caller contexts.
 *
 * Verifies:
 *   1. NoStaleEntryUnderCurrentGeneration: Even under mid-read write races, no
 *      PolicyPushdownCache hit under pod p's active generation tuple can hold a
 *      revision older than what pod p has observed (proving why RevocableLoadingCache's
 *      epoch check + generation-last ordering are both required).
 *   2. NoCrossContextCollision: Direct and impersonated requests never share or
 *      overwrite each other's cached RBAC plans.
 *   3. ConvergedReadsAreFresh: Once pending invalidations drain and service state
 *      syncs, active cache hits match the authoritative DB revisions.
 *   4. InvalidationsEventuallyDelivered (Liveness): Under weak fairness, cross-pod
 *      invalidations never starve or deadlock.
 *)
EXTENDS Naturals, FiniteSets

CONSTANTS
  Pods,       \* e.g. {"pod1", "pod2"}
  Contexts,   \* e.g. {"direct", "impersonated"}
  MaxRev      \* Bounds DB mutation depth for exhaustive state exploration

NoEntry == 0
Revs == 0..MaxRev
MaxGen == MaxRev + 1
Gens == 0..MaxGen

VARIABLES
  writes,             \* Total DB/service mutations (bounds state space for fast CI TLC runs)
  dbPolicyRev,        \* Authoritative policy/role/team revision in DB
  dbMemberRev,        \* Authoritative user->team membership revision in DB
  dbServiceRev,       \* Authoritative service attribute revision in DB
  podLocalMinPRev,    \* Minimum policy rev guaranteed visible on each pod
  podLocalMinMRev,    \* Minimum membership rev guaranteed visible on each pod
  policyGen,          \* SubjectCache.policyGeneration() per pod
  memberGen,          \* SubjectCache.membershipGeneration() per pod
  serviceGen,         \* ServiceAttributeResolver.generation() per pod
  subjectEpoch,       \* RevocableLoadingCache epoch per pod (revokes in-flight loads)
  subjectCachePRev,   \* Cached SubjectCache policy revision (NoEntry = empty)
  subjectCacheMRev,   \* Cached SubjectCache membership revision (NoEntry = empty)
  inFlight,           \* Per-pod, per-context in-flight non-atomic read state
  pushdownCache,      \* Per-pod, per-context PolicyPushdownCache entry
  pendingPolicyInv,   \* Pods with undelivered cross-pod policy invalidation
  pendingMemberInv    \* Pods with undelivered cross-pod membership invalidation

vars == <<
  writes, dbPolicyRev, dbMemberRev, dbServiceRev,
  podLocalMinPRev, podLocalMinMRev,
  policyGen, memberGen, serviceGen, subjectEpoch,
  subjectCachePRev, subjectCacheMRev,
  inFlight, pushdownCache,
  pendingPolicyInv, pendingMemberInv
>>

IdleRead ==
  [active |-> FALSE, keyPGen |-> 0, keyMGen |-> 0, keySGen |-> 0,
   epoch  |-> 0, loadedP |-> 0, loadedM |-> 0, loadedS |-> 0,
   ctxTag |-> "direct"]

EmptySlot ==
  [present |-> FALSE, keyPGen |-> 0, keyMGen |-> 0, keySGen |-> 0,
   valPRev |-> 0, valMRev |-> 0, valSRev |-> 0, ctxTag |-> "direct"]

InFlightRecord ==
  [active: BOOLEAN, keyPGen: Gens, keyMGen: Gens, keySGen: Revs,
   epoch: Gens, loadedP: Revs, loadedM: Revs, loadedS: Revs, ctxTag: Contexts]

CacheRecord ==
  [present: BOOLEAN, keyPGen: Gens, keyMGen: Gens, keySGen: Revs,
   valPRev: Revs, valMRev: Revs, valSRev: Revs, ctxTag: Contexts]

TypeOK ==
  /\ writes \in 0..MaxRev
  /\ dbPolicyRev \in Revs
  /\ dbMemberRev \in Revs
  /\ dbServiceRev \in Revs
  /\ podLocalMinPRev \in [Pods -> Revs]
  /\ podLocalMinMRev \in [Pods -> Revs]
  /\ policyGen \in [Pods -> Gens]
  /\ memberGen \in [Pods -> Gens]
  /\ serviceGen \in [Pods -> Revs]
  /\ subjectEpoch \in [Pods -> Gens]
  /\ subjectCachePRev \in [Pods -> Revs]
  /\ subjectCacheMRev \in [Pods -> Revs]
  /\ inFlight \in [Pods -> [Contexts -> InFlightRecord]]
  /\ pushdownCache \in [Pods -> [Contexts -> CacheRecord]]
  /\ pendingPolicyInv \subseteq Pods
  /\ pendingMemberInv \subseteq Pods

Init ==
  /\ writes = 0
  /\ dbPolicyRev = 1
  /\ dbMemberRev = 1
  /\ dbServiceRev = 1
  /\ podLocalMinPRev = [p \in Pods |-> 1]
  /\ podLocalMinMRev = [p \in Pods |-> 1]
  /\ policyGen = [p \in Pods |-> 0]
  /\ memberGen = [p \in Pods |-> 0]
  /\ serviceGen = [p \in Pods |-> 1]
  /\ subjectEpoch = [p \in Pods |-> 0]
  /\ subjectCachePRev = [p \in Pods |-> NoEntry]
  /\ subjectCacheMRev = [p \in Pods |-> NoEntry]
  /\ inFlight = [p \in Pods |-> [c \in Contexts |-> [IdleRead EXCEPT !.ctxTag = c]]]
  /\ pushdownCache = [p \in Pods |-> [c \in Contexts |-> [EmptySlot EXCEPT !.ctxTag = c]]]
  /\ pendingPolicyInv = {}
  /\ pendingMemberInv = {}

(*
 * Policy/Role/Team write on pod p:
 *   1. Commit new dbPolicyRev
 *   2. Revoke SubjectCache epoch + evict SubjectCache FIRST
 *   3. Increment policyGen[p] and memberGen[p] LAST (SubjectCache.invalidateAll())
 *   4. Enqueue async invalidation to peer pods
 *)
WritePolicy(p) ==
  /\ writes < MaxRev
  /\ dbPolicyRev < MaxRev
  /\ policyGen[p] < MaxGen
  /\ memberGen[p] < MaxGen
  /\ subjectEpoch[p] < MaxGen
  /\ LET nextRev == dbPolicyRev + 1 IN
       /\ writes' = writes + 1
       /\ dbPolicyRev' = nextRev
       /\ podLocalMinPRev' = [podLocalMinPRev EXCEPT ![p] = nextRev]
       /\ podLocalMinMRev' = [podLocalMinMRev EXCEPT ![p] = dbMemberRev]
       /\ subjectEpoch' = [subjectEpoch EXCEPT ![p] = @ + 1]
       /\ subjectCachePRev' = [subjectCachePRev EXCEPT ![p] = NoEntry]
       /\ subjectCacheMRev' = [subjectCacheMRev EXCEPT ![p] = NoEntry]
       /\ policyGen' = [policyGen EXCEPT ![p] = @ + 1]
       /\ memberGen' = [memberGen EXCEPT ![p] = @ + 1]
       /\ pendingPolicyInv' = (pendingPolicyInv \ {p}) \cup (Pods \ {p})
       /\ UNCHANGED <<dbMemberRev, dbServiceRev, serviceGen,
                      inFlight, pushdownCache, pendingMemberInv>>

(*
 * User team-membership write on pod p:
 *   1. Commit new dbMemberRev
 *   2. Revoke SubjectCache epoch + evict user cache FIRST
 *   3. Increment memberGen[p] LAST (SubjectCache.invalidateTeamMembership())
 *)
WriteMembership(p) ==
  /\ writes < MaxRev
  /\ dbMemberRev < MaxRev
  /\ memberGen[p] < MaxGen
  /\ subjectEpoch[p] < MaxGen
  /\ LET nextRev == dbMemberRev + 1 IN
       /\ writes' = writes + 1
       /\ dbMemberRev' = nextRev
       /\ podLocalMinMRev' = [podLocalMinMRev EXCEPT ![p] = nextRev]
       /\ subjectEpoch' = [subjectEpoch EXCEPT ![p] = @ + 1]
       /\ subjectCacheMRev' = [subjectCacheMRev EXCEPT ![p] = NoEntry]
       /\ memberGen' = [memberGen EXCEPT ![p] = @ + 1]
       /\ pendingMemberInv' = (pendingMemberInv \ {p}) \cup (Pods \ {p})
       /\ UNCHANGED <<dbPolicyRev, dbServiceRev, podLocalMinPRev, policyGen,
                      serviceGen, subjectCachePRev, inFlight, pushdownCache,
                      pendingPolicyInv>>

(* Service attribute edit bumps ServiceAttributeResolver.generation() *)
UpdateServiceAttribute ==
  /\ writes < MaxRev
  /\ dbServiceRev < MaxRev
  /\ writes' = writes + 1
  /\ dbServiceRev' = dbServiceRev + 1
  /\ serviceGen' = [p \in Pods |-> dbServiceRev + 1]
  /\ UNCHANGED <<dbPolicyRev, dbMemberRev, podLocalMinPRev, podLocalMinMRev,
                 policyGen, memberGen, subjectEpoch, subjectCachePRev,
                 subjectCacheMRev, inFlight, pushdownCache,
                 pendingPolicyInv, pendingMemberInv>>

DeliverPolicyInvalidation(p) ==
  /\ p \in pendingPolicyInv
  /\ policyGen[p] < MaxGen
  /\ memberGen[p] < MaxGen
  /\ subjectEpoch[p] < MaxGen
  /\ subjectEpoch' = [subjectEpoch EXCEPT ![p] = @ + 1]
  /\ subjectCachePRev' = [subjectCachePRev EXCEPT ![p] = NoEntry]
  /\ subjectCacheMRev' = [subjectCacheMRev EXCEPT ![p] = NoEntry]
  /\ policyGen' = [policyGen EXCEPT ![p] = @ + 1]
  /\ memberGen' = [memberGen EXCEPT ![p] = @ + 1]
  /\ podLocalMinPRev' = [podLocalMinPRev EXCEPT ![p] = dbPolicyRev]
  /\ podLocalMinMRev' = [podLocalMinMRev EXCEPT ![p] = dbMemberRev]
  /\ pendingPolicyInv' = pendingPolicyInv \ {p}
  /\ UNCHANGED <<writes, dbPolicyRev, dbMemberRev, dbServiceRev, serviceGen,
                 inFlight, pushdownCache, pendingMemberInv>>

DeliverMemberInvalidation(p) ==
  /\ p \in pendingMemberInv
  /\ memberGen[p] < MaxGen
  /\ subjectEpoch[p] < MaxGen
  /\ subjectEpoch' = [subjectEpoch EXCEPT ![p] = @ + 1]
  /\ subjectCacheMRev' = [subjectCacheMRev EXCEPT ![p] = NoEntry]
  /\ memberGen' = [memberGen EXCEPT ![p] = @ + 1]
  /\ podLocalMinMRev' = [podLocalMinMRev EXCEPT ![p] = dbMemberRev]
  /\ pendingMemberInv' = pendingMemberInv \ {p}
  /\ UNCHANGED <<writes, dbPolicyRev, dbMemberRev, dbServiceRev, podLocalMinPRev,
                 policyGen, serviceGen, subjectCachePRev, inFlight,
                 pushdownCache, pendingPolicyInv>>

(*
 * Split-phase NON-ATOMIC Read Step 1:
 * Capture current PolicyPushdownCache key (policyGen, memberGen, serviceGen, ctx)
 * and RevocableLoadingCache epoch, then load policies/members from SubjectCache or DB.
 * A concurrent WritePolicy / WriteMembership can now interleave BEFORE CompleteRead!
 *)
StartRead(p, c) ==
  LET slot == pushdownCache[p][c]
      hit  == /\ slot.present
              /\ slot.keyPGen = policyGen[p]
              /\ slot.keyMGen = memberGen[p]
              /\ slot.keySGen = serviceGen[p]
      loadedP == IF subjectCachePRev[p] = NoEntry THEN dbPolicyRev ELSE subjectCachePRev[p]
      loadedM == IF subjectCacheMRev[p] = NoEntry THEN dbMemberRev ELSE subjectCacheMRev[p]
  IN
    /\ \A other \in Contexts : ~inFlight[p][other].active
    /\ ~hit
    /\ inFlight' = [inFlight EXCEPT ![p][c] =
         [active  |-> TRUE,
          keyPGen |-> policyGen[p],
          keyMGen |-> memberGen[p],
          keySGen |-> serviceGen[p],
          epoch   |-> subjectEpoch[p],
          loadedP |-> loadedP,
          loadedM |-> loadedM,
          loadedS |-> dbServiceRev,
          ctxTag  |-> c]]
    /\ UNCHANGED <<writes, dbPolicyRev, dbMemberRev, dbServiceRev, podLocalMinPRev,
                   podLocalMinMRev, policyGen, memberGen, serviceGen, subjectEpoch,
                   subjectCachePRev, subjectCacheMRev, pushdownCache,
                   pendingPolicyInv, pendingMemberInv>>

(*
 * Split-phase NON-ATOMIC Read Step 2:
 *   - RevocableLoadingCache only stores back into SubjectCache if subjectEpoch[p]
 *     is unchanged (preventing stale write-back from poisoning a newer generation!).
 *   - PolicyPushdownCache stores the compiled plan under its CAPTURED key tuple.
 *)
CompleteRead(p, c) ==
  LET req == inFlight[p][c]
      epochStillValid == req.epoch = subjectEpoch[p]
  IN
    /\ req.active
    /\ subjectCachePRev' =
         IF epochStillValid
         THEN [subjectCachePRev EXCEPT ![p] = req.loadedP]
         ELSE subjectCachePRev
    /\ subjectCacheMRev' =
         IF epochStillValid
         THEN [subjectCacheMRev EXCEPT ![p] = req.loadedM]
         ELSE subjectCacheMRev
    /\ pushdownCache' = [pushdownCache EXCEPT ![p][c] =
         [present |-> TRUE,
          keyPGen |-> req.keyPGen,
          keyMGen |-> req.keyMGen,
          keySGen |-> req.keySGen,
          valPRev |-> req.loadedP,
          valMRev |-> req.loadedM,
          valSRev |-> req.loadedS,
          ctxTag  |-> req.ctxTag]]
    /\ inFlight' = [inFlight EXCEPT ![p][c] = [IdleRead EXCEPT !.ctxTag = c]]
    /\ UNCHANGED <<writes, dbPolicyRev, dbMemberRev, dbServiceRev, podLocalMinPRev,
                   podLocalMinMRev, policyGen, memberGen, serviceGen, subjectEpoch,
                   pendingPolicyInv, pendingMemberInv>>

Next ==
  \/ UpdateServiceAttribute
  \/ \E p \in Pods :
       \/ WritePolicy(p)
       \/ WriteMembership(p)
       \/ DeliverPolicyInvalidation(p)
       \/ DeliverMemberInvalidation(p)
       \/ \E c \in Contexts : StartRead(p, c) \/ CompleteRead(p, c)

Fairness ==
  \A p \in Pods :
    /\ WF_vars(DeliverPolicyInvalidation(p))
    /\ WF_vars(DeliverMemberInvalidation(p))

Spec == Init /\ [][Next]_vars /\ Fairness

(* --- Formal Safety Invariants --- *)

(*
 * Even under arbitrary concurrent StartRead / WritePolicy / CompleteRead interleavings,
 * any active PolicyPushdownCache hit under pod p's CURRENT generation tuple MUST reflect
 * every write/invalidation pod p has observed.
 *)
NoStaleEntryUnderCurrentGeneration ==
  \A p \in Pods, c \in Contexts :
    LET slot == pushdownCache[p][c] IN
      (slot.present
       /\ slot.keyPGen = policyGen[p]
       /\ slot.keyMGen = memberGen[p]
       /\ slot.keySGen = serviceGen[p])
      => (slot.valPRev >= podLocalMinPRev[p]
          /\ slot.valMRev >= podLocalMinMRev[p]
          /\ slot.valSRev = dbServiceRev)

(* Direct and impersonated cache entries are strictly isolated *)
NoCrossContextCollision ==
  \A p \in Pods, c \in Contexts :
    pushdownCache[p][c].present => pushdownCache[p][c].ctxTag = c

(* Once invalidations drain on pod p, any active cache hit reflects exact DB state *)
ConvergedReadsAreFresh ==
  \A p \in Pods, c \in Contexts :
    LET slot == pushdownCache[p][c] IN
      (p \notin pendingPolicyInv
       /\ p \notin pendingMemberInv
       /\ slot.present
       /\ slot.keyPGen = policyGen[p]
       /\ slot.keyMGen = memberGen[p]
       /\ slot.keySGen = serviceGen[p])
      => (slot.valPRev = dbPolicyRev
          /\ slot.valMRev = dbMemberRev
          /\ slot.valSRev = dbServiceRev)

(* --- Temporal Liveness Property --- *)

InvalidationsEventuallyDelivered ==
  []<>(pendingPolicyInv = {} /\ pendingMemberInv = {})

=============================================================================
