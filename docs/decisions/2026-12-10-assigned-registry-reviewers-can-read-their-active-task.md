# Assigned registry reviewers can read their active registration task

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** AI Registry maintainers
- **Guard:** `AIRegistryApprovalIT.assignedTeamMemberReadsOnlyTheirActiveRegistrationTask`
- **Related:** ADR:2026-11-25-ai-governance-reads-authorize-each-asset

## Context

A registry can assign registration approval to a team whose members have limited catalog access.
The workflow previously accepted their decisions while the inbox and the task URL hid the request.

## Decision

The task API may return the active registration task to its assigned human reviewer, including
a member of an assigned team, when the reviewer can resolve that task. The API verifies the
workflow instance and target asset. Its restricted response includes task context and an asset
reference with the identity needed for the Tasks link. The asset Tasks tab can use this response
for an existing task whose target matches the URL.

## Consequences

Task assignment grants access to that review for its active lifetime. Reading the asset, its
package contents, its versions, or another task continues to require the corresponding permissions.
Search continues to apply the caller's catalog policy.
