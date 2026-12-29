-------------------- MODULE AccessControlExtensions --------------------
\* Hashes survive mode and privilege changes. Private launch data lives
\* only on the mounted view. An added agent type must not widen a rule.
VARIABLES ai, admin, installed, route, payload, resources
vars == <<ai, admin, installed, route, payload, resources>>
BuiltIn == {"landing", "roles", "policies", "debugger", "audit"}
Routes == BuiltIn \cup {"section", "unknown"}
Pipeline == {"ingestionPipeline"}
Extra == {"automation"}
Enabled == ai /\ admin /\ installed

Init ==
  /\ ai = FALSE /\ admin = FALSE /\ installed = FALSE
  /\ route = "landing" /\ payload = FALSE
  /\ resources = Pipeline

Environment ==
  /\ ai' \in BOOLEAN /\ admin' \in BOOLEAN /\ installed' \in BOOLEAN
  /\ payload' = (payload /\ ai' /\ admin' /\ installed')
  /\ UNCHANGED <<route, resources>>

FollowHash ==
  /\ route' \in Routes /\ payload' = FALSE
  /\ UNCHANGED <<ai, admin, installed, resources>>

Launch ==
  /\ Enabled /\ route \in {"landing", "roles", "policies", "debugger"}
  /\ route' = "section" /\ payload' = TRUE
  /\ UNCHANGED <<ai, admin, installed, resources>>

ChooseAgent ==
  /\ Enabled /\ route = "policies"
  /\ resources' = IF resources = Pipeline THEN Pipeline \cup Extra ELSE Pipeline
  /\ UNCHANGED <<ai, admin, installed, route, payload>>

Next == Environment \/ FollowHash \/ Launch \/ ChooseAgent
Spec == Init /\ [][Next]_vars

Rendered == CASE ~ai -> "closed"
              [] ~admin /\ route \notin {"landing", "audit", "unknown"} -> "denied"
              [] route \in BuiltIn -> route
              [] route = "section" /\ installed -> "extension"
              [] OTHER -> "landing"

Isolation == /\ (Rendered = "extension" => Enabled)
             /\ (payload => Rendered = "extension")
             /\ (ai /\ admin /\ route \in BuiltIn => Rendered = route)
             /\ (ai /\ ~admin /\ route = "audit" => Rendered = "audit")
             /\ (Pipeline \subseteq resources)
ExplicitOnly == [][(resources' # resources) => (Enabled /\ route = "policies")]_vars
=======================================================================
