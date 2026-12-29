------------------------ MODULE PolicyRuleStorage ------------------------
EXTENDS Naturals, Sequences
\* Two explicit sets plus an interleaved candidate agent. Positions are local
\* editor state. No group membership or catalog version goes on the wire.
VARIABLES source, catalog, selection
vars == <<source, catalog, selection>>
Kinds == {"table","service","pipeline"}
Effects == {"allow","deny"}
Bundle(e) == {"edit","delete","deploy","trigger"} \cup
             (IF e = "allow" THEN {"create","view"} ELSE {})
Rule(i,t,e,c,ops) == [pos |-> i, types |-> t, effect |-> e, cond |-> c, actions |-> ops]
Init ==
  /\ catalog = Kinds
  /\ \E e,f \in Effects, c,d \in BOOLEAN, t \in {{"table"},{"service"}} :
     \E a \in {Bundle(f),Bundle(f) \ {"delete"}, {"edit"}} :
       source = <<Rule(1,{"service"},e,c,{"edit"}),
                  Rule(2,{"pipeline"},f,d,a),
                  Rule(3,t,e,~c,{"edit"})>>
  /\ selection = source[1].types
Grow == /\ catalog' = catalog \cup {"new"}
        /\ UNCHANGED <<source,selection>>
Choose == /\ "new" \in catalog
          /\ selection' = selection \cup {"new"}
          /\ UNCHANGED <<catalog,source>>
Next == Grow \/ Choose
Spec == Init /\ [][Next]_vars
Group(s) ==
 LET fold == s[2].effect = s[1].effect /\ s[2].cond = s[1].cond
             /\ s[2].actions = Bundle(s[1].effect) /\ s[2].types = {"pipeline"}
     join == s[1].types \cap s[3].types = {} /\ s[1].cond # s[3].cond
             /\ s[1].actions = s[3].actions /\ s[1].effect = s[3].effect
 IN [sets |-> IF join THEN {s[1],s[3]} ELSE {s[1]},
     companion |-> IF fold THEN {s[2]} ELSE {},
     rest |-> (IF join THEN {} ELSE {s[3]}) \cup (IF fold THEN {} ELSE {s[2]})]
Store(g) == [i \in 1..3 |-> CHOOSE r \in g.sets \cup g.companion \cup g.rest : r.pos=i]
RoundTrip == Store(Group(source)) = source
NoImplicitGrowth == selection \subseteq catalog /\
                    (selection = source[1].types \/ "new" \in selection)
OptInOnly == [][(catalog' # catalog) => selection' = selection]_vars
Monotone == [][selection \subseteq selection']_vars
NoBlockCreate == \A r \in Group(source).companion :
                   r.effect = "deny" => "create" \notin r.actions
Disjoint == \A a,b \in Group(source).sets : a # b => a.types \cap b.types = {}
============================================================================
