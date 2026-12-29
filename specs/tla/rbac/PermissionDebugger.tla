------------------------- MODULE PermissionDebugger -------------------------
(*
  One operation on a persisted asset. "reviewer" means an eligible user
  reviewer. Membership grants belong to the subject. Owner rules here are
  from teams the subject does not belong to. Each rule already matches the
  resource, operation and condition. Explore every subset and trace order.
  Java counterpart: PermissionDebugServiceTest.debuggerAgreesWithEnforcementOnTeamOwnedGlossary
*)
Rules == {"allow", "deny", "ownerAllow", "ownerDeny"}
VARIABLES admin, reviewer, matches, pending, trace, verdict
vars == <<admin, reviewer, matches, pending, trace, verdict>>

Init ==
    /\ admin \in BOOLEAN
    /\ reviewer \in BOOLEAN
    /\ matches \in SUBSET Rules
    /\ pending = IF admin THEN {} ELSE matches \ {"ownerAllow"}
    /\ trace = {}
    /\ verdict = "checking"

RecordRule ==
    /\ \E rule \in pending :
          /\ pending' = pending \ {rule}
          /\ trace' = trace \cup {rule}
    /\ UNCHANGED <<admin, reviewer, matches, verdict>>

Finish ==
    /\ pending = {}
    /\ verdict' = CASE admin -> "admin"
                     [] trace \cap {"deny", "ownerDeny"} # {} -> "denied"
                     [] reviewer -> "reviewer"
                     [] "allow" \in trace -> "allowed"
                     [] OTHER -> "noGrant"
    /\ UNCHANGED <<admin, reviewer, matches, pending, trace>>

Next == RecordRule \/ Finish
Spec == Init /\ [][Next]_vars

Enforced == admin \/ (("allow" \in matches \/ reviewer)
                       /\ "deny" \notin matches /\ "ownerDeny" \notin matches)
DecisionParity == verdict # "checking" =>
    ((verdict \in {"admin", "allowed", "reviewer"}) = Enforced)
AdminBypass == admin => (trace = {} /\ verdict \in {"checking", "admin"})
OwnerAllowsExcluded == "ownerAllow" \notin trace
CompleteSummary == ~admin /\ verdict # "checking" =>
    trace = matches \cap {"allow", "deny", "ownerDeny"}
DenyWins == ~admin /\ verdict # "checking" /\ matches \cap {"deny", "ownerDeny"} # {}
            => verdict = "denied"
=============================================================================
