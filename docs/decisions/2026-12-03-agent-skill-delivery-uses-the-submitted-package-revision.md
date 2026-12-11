# Agents receive the package revision approved by the registry workflow

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial), v2 2026-12-11 (package visibility in patches, approvals and RDF)
- **Deciders:** AI registry implementation team
- **Guard:** `McpIntegrationIT`, `ChangeRequestAdmissionIT`, `AIRegistryApprovalIT`, `JsonLdTranslatorTest`, `RdfEntityWritePlannerTest`
- **Related:** ADR:2026-12-03-mcp-reads-ai-skill-instructions-through-catalog-permissions

## Context

A skill has an editable catalog record and a package that agents load. Review can outlive an edit, and the change-request workflow can hold a proposed edit before it reaches the catalog. Existing records can also carry an Approved stage written before package publication existed.

## Decision

Entering In Review captures the package, its catalog ID, and its version in the existing entity-extension store. Each submission replaces the candidate for that ID. Before opening a task, the registry workflow checks the event’s immutable entity ID and version against the active submission. A delayed event from an earlier submission cannot displace the current task. The decision uses the same ID and version. Completion locks the skill, checks that the run belongs to the current review, records the lifecycle decision, and promotes the captured package in one transaction. Skill edits use version-guarded writes so later submissions have distinct version numbers.

Agents read the release by skill ID. API clients use `GET /v1/aiSkills/{id}/published`. MCP content, manifest and file reads use the same repository resolver. Each transport checks the caller's package permission on the live catalog entity before reading bytes. The resolver joins the live row to its release in one keyed lookup. Catalog authoring and version history continue on their existing routes.

| Event | Agent delivery |
| --- | --- |
| Draft, initial review, or legacy Approved record without a release | No package. A successful registry review creates the first release. |
| Replacement draft or pending registry review | Serve the previous release. Changes to instructions, attachments, package metadata or provenance return the working copy to Draft. |
| Edit held by a change-request workflow | Keep the release. Applying the held edit updates the catalog draft. The registry workflow reviews that package separately. |
| Rejection | Discard the candidate. Continue serving the earlier release, if any. |
| Approved registry decision for the current submission | Replace the instructions, files and package metadata together. The delivered version identifies the submission. |
| Archived, Deprecated, Unprocessed, or deleted | Revoke the release and candidate. Restore or a direct stage edit cannot republish the bytes. A new registry approval is required. |
| Caller loses package access | Deny delivery immediately under the live entity's access policy. |

## Consequences

Storage adds at most two bounded packages per skill. Immutable submission and publication captures survive catalog history maintenance. The server can accept retried and superseded workflow decisions without promoting whichever bytes happen to be current. Acceptance by another workflow of an individual metadata edit leaves the registry release in place.

A JSON Patch that reads instructions or files through `copy`, `move` or `test` requires `ViewAll` before the service evaluates it. The service rejects reads from the document root, stored reference lists and change history because they can include targets with separate access policies. Approval previews and revisions use the caller’s current package permission. Shared review tasks and compact MCP confirmations carry metadata.

## RDF export and upgrades from registry previews

The knowledge graph and entity RDF exports carry discovery metadata. Package instructions, supporting files and both change descriptions stay in the catalog. The relationship writer projects skill links as edges. Inline copies of the reference lists could disclose targets to readers of the skill.

Sites that enabled RDF on an earlier registry preview must restrict access to the graph during upgrade. After all writers are upgraded and earlier writes have drained, run the RDF Indexing application to reconcile AI skills, or run a full graph rebuild. Restore access after the run succeeds. A live update also removes old package literals for the skill it rewrites. Sites upgrading from a release without registry skills have no skill literals to remove.
