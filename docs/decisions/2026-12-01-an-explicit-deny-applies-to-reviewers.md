# An explicit Deny applies to a reviewer

- **Status:** Accepted
- **Revisions:** v1 2026-12-01 (initial); v2 2026-12-01 (`PolicyEvaluator.hasPermission` owns the
  Deny-then-Allow order)
- **Deciders:** backend security
- **Guard:** `PolicyEvaluatorTest.aCallerAllowedWithoutRulesIsStillRefusedByADenyRule`,
  `DefaultAuthorizerTest.aReviewerSkipsAllowRulesButIsCheckedAgainstDenyRules`,
  `DomainReassignmentAuthorizationIT.test_aNamedReviewerCannotMoveADataProductIntoAnUnheldDomain`
- **Related:** ADR:2026-11-03-a-reviewer-is-matched-by-user-id,
  ADR:2026-11-02-ontology-reviewers-vote-without-edit-rights,
  ADR:2026-10-24-any-authorization-honours-an-explicit-deny,
  open-metadata/openmetadata-collate#8771

## Context
`DefaultAuthorizer` lets a user listed in `reviewers` of a persisted entity act on it without an
Allow rule. It skipped Deny rules too, so an admin could not restrict reviewers through policies:
a `Deny EditDomains when !hasDomain()` on data products stopped owners from moving a data product
into a domain they do not hold, but not a user listed as its reviewer. The permissions API the UI
reads never had the reviewer rule, so the UI already applied those Deny rules to reviewers while
writes did not.

## Decision
- A reviewer still needs no Allow rule on the entity it reviews.
- Deny rules are evaluated for a reviewer like for anyone else; a matching Deny refuses the request.
- `PolicyEvaluator.hasPermission` owns the order: Deny rules always run first, and a caller allowed
  without rules (a reviewer) only skips the Allow rules. Callers never run Deny or Allow rules
  themselves, so a new shortcut cannot bypass Deny.
- Admins are unchanged: no policy is evaluated for them.
- The exclusions of ADR:2026-11-02-ontology-reviewers-vote-without-edit-rights and the matching of
  ADR:2026-11-03-a-reviewer-is-matched-by-user-id are unchanged.

## Consequences
- Every explicit Deny rule now restricts reviewers as well, including the seeded ones: a reviewer
  with `DomainOnlyAccessRole` or `TeamOnlyPolicy` is refused on entities outside its domains or
  teams, and a task reviewer who filed a task cannot resolve it (`TaskAuthorPolicy`).
- Reviewer rights cannot be narrowed by removing an Allow rule, because there is none. Making
  reviewer access an editable default policy would remove the reviewer rule from the authorizer
  entirely and needs a migration.
