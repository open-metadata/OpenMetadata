-------------------------- MODULE DebuggerRequests --------------------------
(*
  DebuggerDetails observes only its current React Query key. A different
  subject, asset, action or simulation starts a new observation. Replies to
  detached queries may arrive in any order, including after leaving AI mode.
  Debugger.test.tsx exercises late completion and failure followed by retry.
*)
EXTENDS Naturals

CONSTANT Limit
VARIABLES ai, issued, pending, active, shown, failed
vars == <<ai, issued, pending, active, shown, failed>>
None == 0

Init ==
    /\ ai = TRUE
    /\ issued = 0
    /\ pending = {}
    /\ active = None
    /\ shown = None
    /\ failed = FALSE

Select ==
    /\ ai
    /\ issued < Limit
    /\ issued' = issued + 1
    /\ active' = issued'
    /\ pending' = pending \cup {active'}
    /\ shown' = None
    /\ failed' = FALSE
    /\ UNCHANGED ai

SwitchMode ==
    /\ ai' = ~ai
    /\ active' = None
    /\ shown' = None
    /\ failed' = FALSE
    /\ UNCHANGED <<issued, pending>>

Complete(id, ok) ==
    /\ pending' = pending \ {id}
    /\ IF id = active
          THEN /\ shown' = IF ok THEN id ELSE None
               /\ failed' = ~ok
          ELSE UNCHANGED <<shown, failed>>
    /\ UNCHANGED <<ai, issued, active>>

Next == Select \/ SwitchMode \/ (\E id \in pending, ok \in BOOLEAN : Complete(id, ok))
Spec == Init /\ [][Next]_vars

ClassicIsolation == ~ai => (shown = None /\ ~failed /\ active = None)
CurrentOnly == shown # None => (shown = issued /\ active = shown)
PendingIsBlank == active \in pending => (shown = None /\ ~failed)
TerminalResult == (active # None /\ active \notin pending) => ((shown = active) # failed)
=============================================================================
