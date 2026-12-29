-------------------------- MODULE AccessPreview --------------------------
EXTENDS Naturals, FiniteSets

\* Organization -> department -> group, plus a separate member-specific grant.
Teams == {"org","parent","group"}
Parent == [t \in Teams |-> CASE t="group" -> {"parent"}
                              [] t="parent" -> {"org"}
                              [] OTHER -> {}]
Effects == {"allow","deny","none"}
Members == 1..3
VARIABLES stored, cache, draft, member, admin, frontier, visited, checked, differences
vars == <<stored,cache,draft,member,admin,frontier,visited,checked,differences>>

Init ==
    /\ stored \in [Teams -> Effects]
    /\ cache = stored
    /\ draft = stored
    /\ member \in Effects
    /\ admin \in BOOLEAN
    /\ frontier = {"group"}
    /\ visited = {}
    /\ checked = {}
    /\ differences = {}

Edit ==
    /\ checked = {}
    /\ \E team \in Teams, effect \in Effects : draft' = [draft EXCEPT ![team] = effect]
    /\ UNCHANGED <<stored,cache,member,admin,frontier,visited,checked,differences>>

Walk ==
    /\ frontier # {}
    /\ \E t \in frontier :
         /\ visited' = visited \cup {t}
         /\ frontier' = (frontier \cup Parent[t]) \ visited'
    /\ UNCHANGED <<stored,cache,draft,member,admin,checked,differences>>

Granted(rules, extra, privileged) ==
    privileged \/ ("deny" \notin (rules \cup {extra}) /\ "allow" \in (rules \cup {extra}))
Changed(i, teams, policies) ==
    LET rules == {policies[t] : t \in teams}
    IN Granted(rules,IF i=1 THEN member ELSE "none",i=2 /\ admin) # Granted(rules,"none",FALSE)

\* Small bound exercises truncation with one unchecked member.
Check ==
    /\ frontier = {}
    /\ Cardinality(checked) < 2
    /\ LET i == 1 + Cardinality(checked) IN
       /\ checked' = checked \cup {i}
       /\ differences' = IF Changed(i,visited,cache) \/ Changed(i,visited,draft)
                          THEN differences \cup {i} ELSE differences
    /\ UNCHANGED <<stored,cache,draft,member,admin,frontier,visited>>

Next == Edit \/ Walk \/ Check
Spec == Init /\ [][Next]_vars
Isolated == cache = stored
NoPublish == [][UNCHANGED <<cache,stored>>]_vars
AllAncestors == frontier = {} => visited = Teams
ExactDifferences ==
    /\ checked \subseteq Members
    /\ Cardinality(checked) <= 2
    /\ differences = {i \in checked : Changed(i,Teams,stored) \/ Changed(i,Teams,draft)}
=============================================================================
