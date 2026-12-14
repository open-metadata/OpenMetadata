# The service and domain owner fallback is an empty-assignee strategy

- **Status:** Accepted
- **Revisions:** v1 2026-12-14 (initial)
- **Deciders:** Ram Narayan Balaji
- **Guard:** `ServiceAndDomainOwnersStrategyMigrationTest`, `SetApprovalAssigneesImplTest`, `UserApprovalForm.test.tsx`
- **Related:** ADR:2026-11-20-suggestion-tasks-fall-back-through-every-owner-to-the-admins, #38297, #40523, #40524

## Context

ADR:2026-11-20-suggestion-tasks-fall-back-through-every-owner-to-the-admins added `cascadeOwners`, a
flag on a user approval task's assignees that asks the asset's service owners, then its domains'
owners, before `emptyAssigneeStrategy` runs. Both settings answer one question, who an approval goes
to when no reviewer or owner resolves, but they were stored as two fields. The workflow builder
showed the pair as combined options of one dropdown (#40524), so the stored shape and the choice an
admin makes did not match, and every new strategy would multiply the combinations.

## Decision

`emptyAssigneeStrategy` gains `serviceAndDomainOwners`: when no reviewer or owner resolves, the task
goes to the asset's service's owners, then, when those resolve to no one after team expansion and
without the requester, its domains' owners, then to the admins as `assignAdmins` does. The workflow
builder offers it as one option and writes no `cascadeOwners`.

`cascadeOwners` is deprecated, not removed: a stored or API-supplied `true` is still accepted and
still asks service and domain owners before whatever strategy it is paired with. The 2.1.2 data
migration rewrites every stored approval step that pairs `cascadeOwners: true` with `assignAdmins`,
the seeded `SuggestionTaskWorkflow` included, to `serviceAndDomainOwners` and drops the flag. Other
pairings are left as they are, since rewriting them would change who is asked. The seed stores the
new strategy.

## Consequences

Who receives a task does not change for any stored workflow. A workflow exported before 2.1.2 with
`cascadeOwners` still imports. Owners first and then automatic approval, or owners first and then
an unassigned task, can no longer be chosen in the builder; a step that stores either keeps it
through the deprecated flag. Removing the flag needs a migration for those pairings and a release
that stops accepting it.
