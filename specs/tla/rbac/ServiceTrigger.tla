------------------------ MODULE ServiceTrigger ------------------------
EXTENDS Naturals
VARIABLES app, service, prepared, requested, edit, override, phase
vars == <<app,service,prepared,requested,edit,override,phase>>
Rights == {"allow","deny","missing"}
Services == {"one","two"}
Init ==
    /\ app \in Rights
    /\ service \in [Services -> Rights]
    /\ prepared \in Services \cup {"none"}
    /\ requested \in Services
    /\ edit \in BOOLEAN
    /\ override \in BOOLEAN
    /\ phase = "start"
Next ==
    /\ UNCHANGED <<app,service,prepared,requested,edit,override>>
    /\ CASE phase="start" -> phase'=IF app="deny" THEN "refused" ELSE "prepare"
         [] phase="prepare" -> phase'=IF override /\ ~edit THEN "refused" ELSE "target"
         [] phase="target" -> phase'=IF prepared="none"
                                    THEN IF app="allow" THEN "run" ELSE "refused"
                                    ELSE IF service[prepared]="allow" THEN "run" ELSE "refused"
         [] OTHER -> phase'=phase
Spec == Init /\ [][Next]_vars
Allowed == app # "deny" /\ (~override \/ edit)
           /\ ((prepared="none" /\ app="allow") \/
               (prepared \in Services /\ service[prepared]="allow"))
ExactDecision == phase \in {"run","refused"} => ((phase="run") = Allowed)
NoPayloadGrant == phase="run" /\ requested # prepared /\ app="missing" => prepared \in Services
=======================================================================
