----------------------------- MODULE SelfPreview -----------------------------
EXTENDS Naturals
\* A self preview may replace any name, but can only fetch its own saved definitions.
Roles == {"member", "other"}
Policies == {"read", "private"}
OwnRoles == {"member"}
Saved == [r \in Roles |-> IF r = "member" THEN {"read"} ELSE {"private"}]
OwnPolicies == UNION {Saved[r] : r \in OwnRoles}
VARIABLES assigned, replacements, links, supplied, edits, disabled, applied, phase, fetchedRoles, fetchedPolicies
vars == <<assigned, replacements, links, supplied, edits, disabled, applied, phase, fetchedRoles, fetchedPolicies>>

Init ==
    /\ assigned \in SUBSET Roles
    /\ replacements \in SUBSET Roles
    /\ links \in [replacements -> SUBSET Policies]
    /\ supplied \in SUBSET Policies
    /\ edits \in SUBSET supplied
    /\ disabled \in SUBSET Policies
    /\ applied = {}
    /\ phase = "check"
    /\ fetchedRoles = {}
    /\ fetchedPolicies = {}

Check ==
    /\ phase = "check"
    /\ LET allowed == /\ assigned \subseteq (OwnRoles \cup replacements)
                      /\ edits \subseteq OwnPolicies
                      /\ UNION {links[r] : r \in replacements} \subseteq (OwnPolicies \cup supplied)
       IN phase' = IF allowed THEN "resolve" ELSE "refuse"
    /\ UNCHANGED <<applied, fetchedRoles, fetchedPolicies>>

Resolve ==
    /\ phase = "resolve"
    /\ LET reachable == OwnRoles \cup assigned
           policyRefs == UNION {IF r \in replacements THEN links[r] ELSE Saved[r] : r \in reachable}
       IN /\ fetchedRoles' = reachable \ replacements
          /\ fetchedPolicies' = (policyRefs \ supplied) \cup (policyRefs \cap edits)
          /\ applied' = policyRefs \ (disabled \cap (edits \cup (Policies \ supplied)))
    /\ phase' = "done"

Next == /\ Check \/ Resolve
        /\ UNCHANGED <<assigned, replacements, links, supplied, edits, disabled>>
Spec == Init /\ [][Next]_vars
OnlyOwnSavedDefinitions ==
    /\ fetchedRoles \subseteq OwnRoles
    /\ fetchedPolicies \subseteq OwnPolicies
NoDraftLookup ==
    /\ fetchedRoles \cap replacements = {}
    /\ fetchedPolicies \cap (supplied \ edits) = {}
DisabledEditsRemainInactive == applied \cap edits \cap disabled = {}
=============================================================================
