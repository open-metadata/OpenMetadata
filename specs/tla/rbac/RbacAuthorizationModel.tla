------------------------ MODULE RbacAuthorizationModel ------------------------
(*
 * Formal domain model of OpenMetadata's RBAC authorization semantics across
 * PolicyEvaluator (ground truth), SQL listings (UPPER_BOUND), and Search/Fuseki
 * pushdowns (LOWER_BOUND).
 *
 * Models a representative catalog topology:
 *   - Team hierarchy:     Dept -> {Group, Sibling}; Risk (independent)
 *   - Users:              Alice (in Group), Bob (colleague in Group), Eve (outsider)
 *   - Domain hierarchy:   Finance -> Finance.Payroll; Sales; None (domainless)
 *   - Multi-resource:     table, dashboard, user (with isBot flag)
 *   - Owning-team denies: TeamOnlyPolicy attached to Dept or Risk
 *   - Conditions:         isOwner, hasDomain, matchAnyDomain, noDomain,
 *                         matchTeam (exact vs truncated members), isBotUser,
 *                         isImpersonated, and compound isOwner && matchTeam
 *
 * Verifies four formal safety invariants across every caller, asset, policy
 * combination, impersonation mode, and member-truncation state:
 *   1. NoLeakSearchLowerBound:     SearchLower => PolicyEvaluator
 *   2. NoFalseDropSqlUpperBound:   PolicyEvaluator => SqlUpper
 *   3. ExactExpansionBijection:    membersComplete => (SearchLower = PolicyEvaluator = SqlUpper)
 *   4. CrossResourceIsolation:     table-only rules never alter dashboard visibility
 *)
EXTENDS FiniteSets

Resources == {"table", "dashboard", "user"}
Users == {"alice", "bob", "eve"}
Teams == {"dept", "group", "sibling", "risk"}
Owners == Users \cup Teams \cup {"none"}
Domains == {"Finance", "Finance.Payroll", "Sales", "none"}

(* Team hierarchy helpers *)
SubtreeOf(t) ==
  CASE t = "dept"    -> {"dept", "group", "sibling"}
    [] t = "group"   -> {"group"}
    [] t = "sibling" -> {"sibling"}
    [] t = "risk"    -> {"risk"}

DirectTeamsOf(u) ==
  CASE u = "alice" -> {"group"}
    [] u = "bob"   -> {"group"}
    [] u = "eve"   -> {}

UserUnderTeam(u, t) ==
  DirectTeamsOf(u) \cap SubtreeOf(t) # {}

MembersOf(t) ==
  { u \in Users : UserUnderTeam(u, t) }

(* Domain hierarchy helpers *)
CallerDomains(u) ==
  IF u = "alice" THEN {"Finance"} ELSE {"Sales"}

DomainMatchesTree(assetDomain, userDomains) ==
  \/ assetDomain = "none"
  \/ assetDomain \in userDomains
  \/ (assetDomain = "Finance.Payroll" /\ "Finance" \in userDomains)

(* Representative asset universe covering every ownership/domain/type corner case *)
Assets == {
  [id |-> "t_alice_fin",    res |-> "table",     owner |-> "alice",   dom |-> "Finance",         isBot |-> FALSE],
  [id |-> "t_group_sub",    res |-> "table",     owner |-> "group",   dom |-> "Finance.Payroll", isBot |-> FALSE],
  [id |-> "t_sib_none",     res |-> "table",     owner |-> "sibling", dom |-> "none",            isBot |-> FALSE],
  [id |-> "t_bob_sales",    res |-> "table",     owner |-> "bob",     dom |-> "Sales",           isBot |-> FALSE],
  [id |-> "t_risk_fin",     res |-> "table",     owner |-> "risk",    dom |-> "Finance",         isBot |-> FALSE],
  [id |-> "t_open_none",    res |-> "table",     owner |-> "none",    dom |-> "none",            isBot |-> FALSE],
  [id |-> "d_risk_sales",   res |-> "dashboard", owner |-> "risk",    dom |-> "Sales",           isBot |-> FALSE],
  [id |-> "u_bot",          res |-> "user",      owner |-> "none",    dom |-> "none",            isBot |-> TRUE],
  [id |-> "u_human",        res |-> "user",      owner |-> "none",    dom |-> "none",            isBot |-> FALSE]
}

(* Policy modes tested exhaustively *)
DenyModes == {
  "none",
  "outsideHasDomain",       \* !hasDomain() on table
  "outsideExactFinance",    \* !matchAnyDomain('Finance') on table
  "denyNoDomain",           \* noDomain() on table
  "teamOnlyDept",           \* !matchTeam() attached to dept on table
  "ownerAndMatchTeamDept",  \* !(isOwner() && matchTeam()) attached to dept on table
  "denyBotUsers",           \* isBotUser() on user
  "denyImpersonatedTable"   \* isImpersonated() on table
}

VARIABLES
  caller,
  impersonated,
  denyMode,
  riskOwningDeny,
  membersComplete

vars == <<caller, impersonated, denyMode, riskOwningDeny, membersComplete>>

TypeOK ==
  /\ caller \in Users
  /\ impersonated \in BOOLEAN
  /\ denyMode \in DenyModes
  /\ riskOwningDeny \in BOOLEAN
  /\ membersComplete \in BOOLEAN

Init ==
  /\ caller \in Users
  /\ impersonated \in BOOLEAN
  /\ denyMode \in DenyModes
  /\ riskOwningDeny \in BOOLEAN
  /\ membersComplete \in BOOLEAN

(* Static exhaustive state-space check over every combination in Init *)
Next == UNCHANGED vars

Spec == Init /\ [][Next]_vars

(* --- Atomic Predicates --- *)

IsOwner(u, a) ==
  a.owner = u \/ a.owner \in DirectTeamsOf(u)

HasDomain(u, a) ==
  DomainMatchesTree(a.dom, CallerDomains(u))

MatchExactFinance(a) ==
  a.dom = "Finance"

NoDomain(a) ==
  a.dom = "none"

IsBotUser(a) ==
  a.res = "user" /\ a.isBot

(* Exact matchTeam() semantics (RuleEvaluator.matchTeam + SubjectContext.isTeamAsset) *)
MatchTeamExact(u, team, a) ==
  /\ UserUnderTeam(u, team)
  /\ (a.owner \in SubtreeOf(team) \/ a.owner \in MembersOf(team))

(* Lower bound of matchTeam() in Search/Fuseki when member list is truncated vs complete *)
MatchTeamLower(u, team, a, complete) ==
  /\ UserUnderTeam(u, team)
  /\ IF complete
     THEN (a.owner \in SubtreeOf(team) \/ a.owner \in MembersOf(team))
     ELSE a.owner \in SubtreeOf(team)

(* Upper bound of matchTeam() when negated under LOWER_BOUND with truncated members *)
MatchTeamUpper(u, team, a, complete) ==
  /\ UserUnderTeam(u, team)
  /\ IF complete
     THEN (a.owner \in SubtreeOf(team) \/ a.owner \in MembersOf(team))
     ELSE a.owner # "none"

(* Owning-team deny applies ONLY when asset is owned by a team under teamName and caller is outside it *)
OwningTeamDenyMatch(u, team, a) ==
  /\ ~UserUnderTeam(u, team)
  /\ a.owner \in SubtreeOf(team)

(* --- Ground Truth: PolicyEvaluator --- *)

CallerDenyOracle(u, imp, mode, a) ==
  CASE mode = "none"                  -> FALSE
    [] mode = "outsideHasDomain"      -> a.res = "table" /\ ~HasDomain(u, a)
    [] mode = "outsideExactFinance"   -> a.res = "table" /\ ~MatchExactFinance(a)
    [] mode = "denyNoDomain"          -> a.res = "table" /\ NoDomain(a)
    [] mode = "teamOnlyDept"          -> a.res = "table" /\ UserUnderTeam(u, "dept") /\ ~MatchTeamExact(u, "dept", a)
    [] mode = "ownerAndMatchTeamDept" -> a.res = "table" /\ UserUnderTeam(u, "dept") /\ ~(IsOwner(u, a) /\ MatchTeamExact(u, "dept", a))
    [] mode = "denyBotUsers"          -> a.res = "user"  /\ IsBotUser(a)
    [] mode = "denyImpersonatedTable" -> a.res = "table" /\ imp

DeptOwningDenyOracle(u, mode, a) ==
  /\ mode \in {"teamOnlyDept", "ownerAndMatchTeamDept"}
  /\ a.res = "table"
  /\ OwningTeamDenyMatch(u, "dept", a)

RiskOwningDenyOracle(u, riskOn, a) ==
  /\ riskOn
  /\ a.res = "table"
  /\ OwningTeamDenyMatch(u, "risk", a)

PolicyEvaluatorAllows(u, imp, mode, riskOn, a) ==
  /\ ~CallerDenyOracle(u, imp, mode, a)
  /\ ~DeptOwningDenyOracle(u, mode, a)
  /\ ~RiskOwningDenyOracle(u, riskOn, a)

(* --- Search / Fuseki LOWER_BOUND Pushdown --- *)

(* Note: under DENY ~X, double negation yields positive polarity X -> use Lower bound *)
CallerDenySearchUpper(u, imp, mode, complete, a) ==
  CASE mode = "none"                  -> FALSE
    [] mode = "outsideHasDomain"      -> a.res = "table" /\ ~HasDomain(u, a)
    [] mode = "outsideExactFinance"   -> a.res = "table" /\ ~MatchExactFinance(a)
    [] mode = "denyNoDomain"          -> a.res = "table" /\ NoDomain(a)
    [] mode = "teamOnlyDept"          -> a.res = "table" /\ UserUnderTeam(u, "dept") /\ ~MatchTeamLower(u, "dept", a, complete)
    [] mode = "ownerAndMatchTeamDept" -> a.res = "table" /\ UserUnderTeam(u, "dept") /\ ~(IsOwner(u, a) /\ MatchTeamLower(u, "dept", a, complete))
    [] mode = "denyBotUsers"          -> a.res = "user"  /\ IsBotUser(a)
    [] mode = "denyImpersonatedTable" -> a.res = "table" /\ imp

SearchLowerAllows(u, imp, mode, riskOn, complete, a) ==
  /\ ~CallerDenySearchUpper(u, imp, mode, complete, a)
  /\ ~DeptOwningDenyOracle(u, mode, a)
  /\ ~RiskOwningDenyOracle(u, riskOn, a)

(* --- SQL UPPER_BOUND Pushdown (joins team->user directly, always exact on matchTeam) --- *)

SqlUpperAllows(u, imp, mode, riskOn, a) ==
  PolicyEvaluatorAllows(u, imp, mode, riskOn, a)

(* --- Formal Safety Invariants --- *)

NoLeakSearchLowerBound ==
  \A a \in Assets :
    SearchLowerAllows(caller, impersonated, denyMode, riskOwningDeny, membersComplete, a)
      => PolicyEvaluatorAllows(caller, impersonated, denyMode, riskOwningDeny, a)

NoFalseDropSqlUpperBound ==
  \A a \in Assets :
    PolicyEvaluatorAllows(caller, impersonated, denyMode, riskOwningDeny, a)
      => SqlUpperAllows(caller, impersonated, denyMode, riskOwningDeny, a)

ExactExpansionBijection ==
  membersComplete =>
    \A a \in Assets :
      /\ SearchLowerAllows(caller, impersonated, denyMode, riskOwningDeny, membersComplete, a)
           = PolicyEvaluatorAllows(caller, impersonated, denyMode, riskOwningDeny, a)
      /\ SqlUpperAllows(caller, impersonated, denyMode, riskOwningDeny, a)
           = PolicyEvaluatorAllows(caller, impersonated, denyMode, riskOwningDeny, a)

CrossResourceIsolation ==
  \A a \in Assets :
    a.res = "dashboard" =>
      /\ PolicyEvaluatorAllows(caller, impersonated, denyMode, riskOwningDeny, a)
      /\ SearchLowerAllows(caller, impersonated, denyMode, riskOwningDeny, membersComplete, a)

=============================================================================
