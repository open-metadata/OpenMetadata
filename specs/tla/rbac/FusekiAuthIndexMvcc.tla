------------------------ MODULE FusekiAuthIndexMvcc ------------------------
(*
 * Formal model of Fuseki's AuthIndexRegistry + TDB2 MVCC transaction snapshot
 * synchronization and compaction resilience (open-metadata/jena#25 + OpenMetadata
 * Fuseki Policy AST client).
 *
 * Models:
 *   - TDB2 storage instances (incremented whenever DatabaseMgr.compact switches
 *     the active DatasetGraphTDB and allocates fresh NodeIds)
 *   - TDB2 MVCC dataVersion per instance (incremented atomically on each write)
 *   - Concurrent readers opening MVCC read transactions at snapshot (inst, ver),
 *     checking AuthIndexRegistry, building AuthIndex inside their MVCC snapshot,
 *     and updating the cached slot only when the snapshot is >= the cached version
 *     for the same TDB2 instance
 *
 * Verifies three core safety invariants:
 *   1. ReaderAlwaysMatchesOwnMvccSnapshot: Every active query's AuthIndex was
 *      built from the exact (tdbInstance, dataVersion) of its own MVCC read txn.
 *   2. CompactionNeverServesOldNodeIds: No reader on a compacted TDB2 instance
 *      ever uses an AuthIndex (and NodeId map) built for a prior TDB2 instance.
 *   3. CacheNeverRegressesWithinInstance: Once AuthIndexRegistry caches version V
 *      for TDB2 instance I, an older slow reader on (I, V_old < V) never overwrites
 *      the cached slot with V_old.
 *)
EXTENDS Naturals

CONSTANTS
  Readers,        \* e.g. {"r1", "r2"}
  MaxWrites,      \* bounds TDB2 writes per run
  MaxCompactions  \* bounds TDB2 compaction switches per run

NoSnap == [inst |-> 0, ver |-> 0]

VARIABLES
  tdbInst,        \* Active TDB2 DatasetGraphTDB instance id (1..1+MaxCompactions)
  tdbVer,         \* Active TDB2 MVCC dataVersion on tdbInst (0..MaxWrites)
  writes,         \* Total writes performed
  compactions,    \* Total compactions performed
  cached,         \* Single cached AuthIndexRegistry snapshot: [present, inst, ver]
  maxCachedVer,   \* Ghost variable: highest cached ver observed for current tdbInst
  readerState,    \* Per-reader state: "idle", "in_txn", "served"
  readerTxn,      \* Per-reader MVCC snapshot captured at beginRead(): [inst, ver]
  readerUsed      \* Per-reader AuthIndex snapshot actually used for query execution

vars == <<
  tdbInst, tdbVer, writes, compactions,
  cached, maxCachedVer,
  readerState, readerTxn, readerUsed
>>

SnapRecord == [inst: 0..(1 + MaxCompactions), ver: 0..MaxWrites]

TypeOK ==
  /\ tdbInst \in 1..(1 + MaxCompactions)
  /\ tdbVer \in 0..MaxWrites
  /\ writes \in 0..MaxWrites
  /\ compactions \in 0..MaxCompactions
  /\ cached \in [present: BOOLEAN, inst: 0..(1 + MaxCompactions), ver: 0..MaxWrites]
  /\ maxCachedVer \in 0..MaxWrites
  /\ readerState \in [Readers -> {"idle", "in_txn", "served"}]
  /\ readerTxn \in [Readers -> SnapRecord]
  /\ readerUsed \in [Readers -> SnapRecord]

Init ==
  /\ tdbInst = 1
  /\ tdbVer = 0
  /\ writes = 0
  /\ compactions = 0
  /\ cached = [present |-> FALSE, inst |-> 0, ver |-> 0]
  /\ maxCachedVer = 0
  /\ readerState = [r \in Readers |-> "idle"]
  /\ readerTxn = [r \in Readers |-> NoSnap]
  /\ readerUsed = [r \in Readers |-> NoSnap]

(* TDB2 commits a write transaction, atomically advancing dataVersion. *)
TdbWrite ==
  /\ writes < MaxWrites
  /\ tdbVer' = tdbVer + 1
  /\ writes' = writes + 1
  /\ UNCHANGED <<tdbInst, compactions, cached, maxCachedVer, readerState, readerTxn, readerUsed>>

(* TDB2 compacts, switching DatasetGraphSwitchable to a new DatasetGraphTDB instance. *)
TdbCompact ==
  /\ compactions < MaxCompactions
  /\ tdbInst' = tdbInst + 1
  /\ tdbVer' = 0
  /\ compactions' = compactions + 1
  /\ maxCachedVer' = 0
  /\ UNCHANGED <<writes, cached, readerState, readerTxn, readerUsed>>

(* Reader starts a TDB2 MVCC read transaction, pinning (tdbInst, tdbVer). *)
BeginRead(r) ==
  /\ readerState[r] = "idle"
  /\ readerState' = [readerState EXCEPT ![r] = "in_txn"]
  /\ readerTxn' = [readerTxn EXCEPT ![r] = [inst |-> tdbInst, ver |-> tdbVer]]
  /\ readerUsed' = [readerUsed EXCEPT ![r] = NoSnap]
  /\ UNCHANGED <<tdbInst, tdbVer, writes, compactions, cached, maxCachedVer>>

(* Fast-path cache hit when AuthIndexRegistry matches (inst, ver) exactly. *)
ResolveCacheHit(r) ==
  /\ readerState[r] = "in_txn"
  /\ cached.present
  /\ cached.inst = readerTxn[r].inst
  /\ cached.ver = readerTxn[r].ver
  /\ readerState' = [readerState EXCEPT ![r] = "served"]
  /\ readerUsed' = [readerUsed EXCEPT ![r] = [inst |-> cached.inst, ver |-> cached.ver]]
  /\ UNCHANGED <<tdbInst, tdbVer, writes, compactions, cached, maxCachedVer, readerTxn>>

(* Cache miss: build AuthIndex from reader's MVCC snapshot and cache only if not regressive. *)
ResolveBuild(r) ==
  /\ readerState[r] = "in_txn"
  /\ ~(cached.present /\ cached.inst = readerTxn[r].inst /\ cached.ver = readerTxn[r].ver)
  /\ LET snap == readerTxn[r]
         shouldCache ==
           IF snap.inst # tdbInst THEN
             (* Retired pre-compaction instance (currentTdb != tdb in AuthIndexRegistry) *)
             FALSE
           ELSE IF cached.present /\ cached.inst = snap.inst THEN
             snap.ver >= cached.ver
           ELSE
             TRUE
     IN
       /\ readerState' = [readerState EXCEPT ![r] = "served"]
       /\ readerUsed' = [readerUsed EXCEPT ![r] = snap]
       /\ IF shouldCache THEN
            /\ cached' = [present |-> TRUE, inst |-> snap.inst, ver |-> snap.ver]
            /\ maxCachedVer' =
                 IF snap.inst = tdbInst /\ snap.ver > maxCachedVer THEN snap.ver ELSE maxCachedVer
          ELSE
            /\ UNCHANGED <<cached, maxCachedVer>>
  /\ UNCHANGED <<tdbInst, tdbVer, writes, compactions, readerTxn>>

(* Reader finishes its query and closes the read transaction. *)
EndRead(r) ==
  /\ readerState[r] = "served"
  /\ readerState' = [readerState EXCEPT ![r] = "idle"]
  /\ readerTxn' = [readerTxn EXCEPT ![r] = NoSnap]
  /\ readerUsed' = [readerUsed EXCEPT ![r] = NoSnap]
  /\ UNCHANGED <<tdbInst, tdbVer, writes, compactions, cached, maxCachedVer>>

Next ==
  \/ TdbWrite
  \/ TdbCompact
  \/ \E r \in Readers : BeginRead(r) \/ ResolveCacheHit(r) \/ ResolveBuild(r) \/ EndRead(r)

Spec == Init /\ [][Next]_vars

(* Invariant 1: Every served query uses an AuthIndex matching its exact MVCC snapshot. *)
ReaderAlwaysMatchesOwnMvccSnapshot ==
  \A r \in Readers :
    (readerState[r] = "served") => (readerUsed[r] = readerTxn[r])

(* Invariant 2: Compaction never serves NodeIds from an earlier TDB2 instance. *)
CompactionNeverServesOldNodeIds ==
  \A r \in Readers :
    (readerState[r] = "served") => (readerUsed[r].inst = readerTxn[r].inst)

(* Invariant 3: Within the active TDB2 instance, the cached snapshot never regresses. *)
CacheNeverRegressesWithinInstance ==
  (cached.present /\ cached.inst = tdbInst) => (cached.ver >= maxCachedVer)

=============================================================================
