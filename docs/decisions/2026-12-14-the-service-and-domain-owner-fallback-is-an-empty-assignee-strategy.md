# The service and domain owner fallback is an empty-assignee strategy

- **Status:** Accepted
- **Revisions:** v1 2026-12-14 (initial)
- **Deciders:** Ram Narayan Balaji, Karan Hotchandani
- **Guard:** `ServiceAndDomainOwnersStrategyMigrationTest`, `SetApprovalAssigneesImplTest`, `UserApprovalForm.test.tsx`
- **Related:** ADR:2026-11-20-suggestion-tasks-fall-back-through-every-owner-to-the-admins, #38297, #40523, #40524

## Context

ADR:2026-11-20-suggestion-tasks-fall-back-through-every-owner-to-the-admins added `cascadeOwners`, a
flag on a user approval task's assignees that asks the asset's service owners, then its domains'
owners, before `emptyAssigneeStrategy` runs. Both settings answer one question, who an approval goes
to when no reviewer or owner resolves, but they were stored as two fields. The workflow builder
showed the pair as combined options of one dropdown (#40524), so the stored shape and the choice an
admin makes did not match.

## Decision

`emptyAssigneeStrategy` gains two values. `serviceAndDomainOwners`: when no reviewer or owner
resolves, the task goes to the asset's service's owners, then, when those resolve to no one after
team expansion and without the requester, its domains' owners, then to the admins as
`assignAdmins` does. `domainOwners`: the same without the service's owners. The workflow builder
offers both as options.

`cascadeOwners` is removed from the schema. The generated class rejects an unknown field, so the
2.1.2 data migration removes it from every stored approval step, in the workflows and in their
version history, as the first step of that version: a step with the flag on stores
`serviceAndDomainOwners`, whatever strategy it was paired with, so it keeps asking the service and
domain owners and ends with the admins; a step with the flag off keeps its strategy. The seed
stores the new strategy. A process deployed before the upgrade still carries the flag in its
deployed assignee rule and keeps honouring it until it ends.

## Consequences

`SuggestionTaskWorkflow` routes as #38297 intended. A step that paired the flag with `none` or
`wait` now ends with the admins instead of approving or waiting; nobody it asked before is lost. An
API call or a workflow exported before 2.1.2 that sends `cascadeOwners` is rejected with 400, so
the field must be dropped from such payloads.
