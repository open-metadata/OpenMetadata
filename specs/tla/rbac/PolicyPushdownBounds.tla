------------------------ MODULE PolicyPushdownBounds ------------------------
(*
 * Formal model of OpenMetadata's unified RBAC policy compiler and polarity-aware
 * bound renderer (RowFilterCompiler + PolicyPushdown.Bound.{LOWER_BOUND, UPPER_BOUND}).
 *
 * Models Kleene / interval-valued predicates: every atomic condition has a true
 * runtime value `actual \in BOOLEAN` and a compiled interval `[lo, hi]` with
 * `lo => actual => hi`:
 *   - Exact leaf:        lo = actual /\ hi = actual
 *   - Approximated leaf: lo = FALSE  /\ hi = TRUE
 *   - Partial lower:     lo = FALSE  /\ hi = actual  (or lo = actual /\ hi = TRUE)
 *
 * Verifies three core invariants across ALLOW, caller DENY, owning-team DENY,
 * AND, OR, NOT, EQ, and Ternary combinators:
 *   1. NoLeakLowerBound:      LOWER_BOUND(compiled) => Oracle(actual)
 *   2. NoFalseDropUpperBound: Oracle(actual) => UPPER_BOUND(compiled)
 *   3. ExactPlanBijection:    IsExact(compiled) => (LOWER = Oracle /\ UPPER = Oracle)
 *)
EXTENDS Naturals

CONSTANTS MaxSteps

(* Valid sound leaf interval: lo => actual => hi *)
ValidLeaf ==
  { r \in [actual: BOOLEAN, lo: BOOLEAN, hi: BOOLEAN] :
      (r.lo => r.actual) /\ (r.actual => r.hi) }

ExactOf(r) == r.lo = r.hi

(* Polarity-aware bound selection matching PolicyPushdown / SqlRowFilterRenderer / SearchPolicyPushdown *)
SelectBound(lo, hi, negated, wantUpper) ==
  IF (wantUpper # negated) THEN hi ELSE lo

(* Interval lifting for boolean combinators *)
AndInterval(a, b) ==
  [actual |-> a.actual /\ b.actual,
   lo     |-> a.lo /\ b.lo,
   hi     |-> a.hi /\ b.hi]

OrInterval(a, b) ==
  [actual |-> a.actual \/ b.actual,
   lo     |-> a.lo \/ b.lo,
   hi     |-> a.hi \/ b.hi]

(* Negation flips lo and hi — equivalent to flipping `negated` in the renderer *)
NotInterval(a) ==
  [actual |-> ~a.actual,
   lo     |-> ~a.hi,
   hi     |-> ~a.lo]

(* SpEL `a == b` compiled as (a && b) || (!a && !b) *)
EqInterval(a, b) ==
  OrInterval(AndInterval(a, b), AndInterval(NotInterval(a), NotInterval(b)))

(* SpEL `c ? t : e` compiled as (c && t) || (!c && e) *)
TernaryInterval(c, t, e) ==
  OrInterval(AndInterval(c, t), AndInterval(NotInterval(c), e))

(*
 * PolicyEvaluator / RowFilterCompiler effective access:
 *   effective = allow /\ ~callerDeny /\ ~owningTeamDeny
 *)
EffectiveDecision(allow, callerDeny, owningTeamDeny) ==
  AndInterval(
    allow,
    AndInterval(NotInterval(callerDeny), NotInterval(owningTeamDeny)))

VARIABLES
  allowRule,
  callerDenyRule,
  owningTeamDenyRule,
  step

vars == <<allowRule, callerDenyRule, owningTeamDenyRule, step>>

TypeOK ==
  /\ allowRule \in ValidLeaf
  /\ callerDenyRule \in ValidLeaf
  /\ owningTeamDenyRule \in ValidLeaf
  /\ step \in 0..MaxSteps

Init ==
  /\ allowRule \in ValidLeaf
  /\ callerDenyRule \in ValidLeaf
  /\ owningTeamDenyRule \in ValidLeaf
  /\ step = 0

(* Apply any supported SpEL combinator to evolve the rule expressions *)
CombineAllowAnd ==
  /\ step < MaxSteps
  /\ \E rhs \in ValidLeaf :
       allowRule' = AndInterval(allowRule, rhs)
  /\ UNCHANGED <<callerDenyRule, owningTeamDenyRule>>
  /\ step' = step + 1

CombineAllowOr ==
  /\ step < MaxSteps
  /\ \E rhs \in ValidLeaf :
       allowRule' = OrInterval(allowRule, rhs)
  /\ UNCHANGED <<callerDenyRule, owningTeamDenyRule>>
  /\ step' = step + 1

NegateAllow ==
  /\ step < MaxSteps
  /\ allowRule' = NotInterval(allowRule)
  /\ UNCHANGED <<callerDenyRule, owningTeamDenyRule>>
  /\ step' = step + 1

CombineDenyEq ==
  /\ step < MaxSteps
  /\ \E rhs \in ValidLeaf :
       callerDenyRule' = EqInterval(callerDenyRule, rhs)
  /\ UNCHANGED <<allowRule, owningTeamDenyRule>>
  /\ step' = step + 1

CombineDenyTernary ==
  /\ step < MaxSteps
  /\ \E cond \in ValidLeaf, alt \in ValidLeaf :
       callerDenyRule' = TernaryInterval(cond, callerDenyRule, alt)
  /\ UNCHANGED <<allowRule, owningTeamDenyRule>>
  /\ step' = step + 1

CombineOwningTeamDeny ==
  /\ step < MaxSteps
  /\ \E rhs \in ValidLeaf :
       owningTeamDenyRule' = OrInterval(owningTeamDenyRule, rhs)
  /\ UNCHANGED <<allowRule, callerDenyRule>>
  /\ step' = step + 1

Stutter ==
  /\ step = MaxSteps
  /\ UNCHANGED vars

Next ==
  \/ CombineAllowAnd
  \/ CombineAllowOr
  \/ NegateAllow
  \/ CombineDenyEq
  \/ CombineDenyTernary
  \/ CombineOwningTeamDeny
  \/ Stutter

Spec == Init /\ [][Next]_vars

(* --- Core Formal Safety Invariants --- *)

Compiled == EffectiveDecision(allowRule, callerDenyRule, owningTeamDenyRule)

(* Search / Fuseki fail-closed invariant: LOWER_BOUND never leaks a denied row *)
NoLeakLowerBound ==
  Compiled.lo => Compiled.actual

(* SQL post-filtered list invariant: UPPER_BOUND never drops an allowed row *)
NoFalseDropUpperBound ==
  Compiled.actual => Compiled.hi

(* Exact plan invariant: whenever no approximation survives, bounds match oracle exactly *)
ExactPlanBijection ==
  ExactOf(Compiled) => (Compiled.lo = Compiled.actual /\ Compiled.hi = Compiled.actual)

=============================================================================
