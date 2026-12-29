# Permission previews evaluate request-local policy inputs

- **Status:** Accepted
- **Revisions:** v1 2026-12-26 (initial)
- **Deciders:** OpenMetadata access control implementation
- **Guard:** `AccessPreviewTest`, `AccessPermissionPreviewIT`, `AccessPreview.tla`, `SelfPreview.tla`
- **Related:** ADR:2026-11-03-an-owning-teams-allow-rules-stay-with-its-members

## Context

An editor needs to explain the effect of a proposed change before saving it. Publishing
temporary rules to a shared subject cache would let another request act on the proposal.

## Decision

`POST /v1/permissions/debug/evaluate` compares up to 25 principals against 50 checks.
Administrators may inspect any principal. Other callers may inspect only their own user.
`GET /v1/permissions/debug/team/{name}` requires an administrator. Both accept authenticated
impersonated reads under the effective identity.

For a non-admin self preview, a draft may reference only roles and policies supplied in full
by the draft or already assigned directly or through team membership. Reject unrelated names
with 403 before resolving those references, even if the name does not exist. Otherwise,
assigning a role in a draft could reveal policies the caller has never been assigned.
For the same reason, a self preview may supply only owner teams the caller belongs to or
that already own the asset. An administrator may simulate any owner.

A draft replaces named definitions and adds assignments within the request. A base version
identifies the saved edit for the author. Replacing rules retains the saved enabled flag.
Disabled policies contribute no allows or denies. Previewing neither commits nor reserves a version.
The debugger and preview use the same compiled rules. Admin wins, then matching denies,
then reviewer or matching allows. A missing grant refuses access. A type check can defer an
asset-dependent result. An explicit owner, tag or domain list replaces that attribute for the
check, including an empty list.

## Consequences

A team baseline includes parent grants through Organization. The response compares up to
200 members, returns only differences from the team in either decision, and includes the
total and checked counts. These bounds limit the work for interactive comparisons. Rule
steps are optional. A step includes `conditionResult` only when the expression ran. The
membership steps begin with Organization, descend through teams and end with direct user
roles. A source path runs from the policy attachment down to the principal. The separate
owner-only paths end at `ownerTeam`, the actual asset owner, even for an ancestor's deny.
Owner roles never enter that path. A preview grants no rights and never replaces enforcement
on the asset.
