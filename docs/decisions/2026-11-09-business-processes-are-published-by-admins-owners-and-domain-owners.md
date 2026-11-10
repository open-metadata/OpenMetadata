# A business process is published only by an admin, an owner of it, directly or through a team, or an owner of one of its domains

- **Status:** Accepted
- **Revisions:** v1 2026-11-09 (initial) · v2 2026-11-10 (what ownership guarantees)
- **Deciders:** Harsha. The rule comes from the Business Process Designer spec v0.1 section 7 ("Publish: Owner or domain owner"), which Harsha set as the target. Letting admins publish and checking no extra `EditAll` are defaults chosen during implementation. Harsha did not make those calls.
- **Guard:** `BusinessProcessPublishIT.anEditorWhoOwnsNothing_cannotPublish`, `BusinessProcessPublishIT.anOwner_publishes`, `BusinessProcessPublishIT.aMemberOfAnOwningTeam_publishes`, `BusinessProcessPublishIT.anOwnerOfTheDomain_publishes`, `useCanPublish.test.ts`
- **Related:** ADR:2026-11-09-business-process-publication-status-is-derived-and-draft-reads-need-editall, ADR:2026-11-09-agents-only-read-published-business-processes

## Context
A publish replaces what every viewer, agent and asset page sees. The right to edit the draft is
`EditAll`, and a role can grant it to people who are not accountable for the process. The spec names
owners and domain owners as the people who publish.

## Decision
`PUT /v1/businessProcesses/{id}/publish` first authorizes `ViewBasic` on the process. Then
`BusinessProcessAccess.requirePublisher` admits the caller when `SubjectContext.isAdmin()` holds,
when `isOwner` holds for the process's owners, which covers members of an owning team, or when
`isOwner` holds for the owners of one of its domains. Any other caller gets 403 with
`BusinessProcessAccess.PUBLISH_RULE`. No policy operation grants publish. `EditAll` alone does not
admit a caller, and an owner needs no `EditAll` to publish (see the amendment on ownership).

The designer's `useCanPublish` hook applies the same rule to show **Publish**, and reads domain
owners only when the caller is neither an admin nor an owner. The server decides.

Every other right is an ordinary operation on `businessProcess`: `ViewBasic` to read, `Create` to
create, import or duplicate, `EditAll` to save the draft, edit metadata or change links (plus
`EditLineage` on each linked entity), `Delete` to delete. Delete is soft and restorable by default.

## Consequences
A policy cannot give publish to a role. A policy can refuse it to an owner only by denying
`ViewBasic` on the process. A process with no owner
and no domain owner can be published only by an admin. To let a policy decide, add a `Publish`
operation to the schema and the resource, and change `requirePublisher` and its IT cases together.

## Amendment (v2, 2026-11-10): ownership is governed by EditOwners
Publish requires ownership, and ownership is an ordinary field. `EditAll` includes `EditOwners` and
`EditDomains`, so an editor who holds `EditAll` can add themselves to `/owners` of the process, and
add a domain they own to `/domains`, and then publish. That is the platform's ownership model for
every entity, and this record does not change it. v1 said `EditAll` is "neither needed nor
enough", which holds for one request but not for two.

An administrator who wants only designated owners to publish denies `EditOwners` and `EditDomains`
on `businessProcess` to editors, through a policy rule with the `Deny` effect. Owners the
administrator names still publish.
