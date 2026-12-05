# MCP configuration writes are compare-and-set guarded, deployment-checked, and audited in one transaction

- **Status:** Accepted
- **Revisions:** v1 2026-11-25 (initial); v2 2026-12-05 (per-panel version tokens, `readOnly` required on tool policy, audit-only alert exclusion)
- **Deciders:** Nam Huynh
- **Guard:** `McpConfigurationStoreTest`, `McpConfigurationVersionTest`, `McpConfigurationAuditTest`, `SystemResourceMcpConfigurationTest`, `SettingsSourceServiceTest`, `AlertMatchingTest`, `McpToolManagementIT`
- **Related:** #39217, ADR:2026-11-04-mcp-read-only-mode-hides-write-tools, ADR:2026-11-05-mcp-admins-can-disable-single-tools, ADR:2026-11-12-mcp-turns-off-at-request-time

## Context

`mcpConfiguration` governs OAuth origins, redirect allowlists, dynamic client registration,
read-only mode, offered tools, and disabled MCP tools. Previously, `PUT /v1/system/mcp/config` and
generic `/v1/system/settings` overwrote the whole setting without optimistic concurrency or a
`ChangeEvent` audit record, so concurrent saves of server settings and tool controls could clobber
each other, and generic `/v1/system/settings` writes could mutate `mcpConfiguration` without URI
validation or audit logging.

## Decision

- Route all `mcpConfiguration` writes — `PUT /v1/system/mcp/config`,
  `PUT /v1/system/mcp/tools/policy`, `PUT /v1/system/settings` (`mcpConfiguration`),
  `PATCH /v1/system/settings/mcpConfiguration`, and
  `POST /v1/system/settings/source/mcpConfiguration/adopt` — through `McpConfigurationStore`,
  validating JSR-303 constraints (`maxResponseChars`, etc.), URI rules, and non-blank
  `disabledTools`.
- Persist writes through `McpConfigurationStore` using `insertSettingsIfAbsent` and
  `updateSettingsIfCurrent` (up to 5 compare-and-set attempts, answering `412 Precondition Failed`
  when concurrent writes keep winning), while enforcing `SettingsWriteGuard.assertWritable` for
  deployment-owned fields (`409 Conflict`). Direct MCP endpoints (`/mcp/config` and
  `/mcp/tools/policy`) reload the saving server immediately and acknowledge the local write; generic
  `/system/settings` writes leave the local write unacknowledged so `SettingsChangeWatcher` applies
  and retries the reload on every server (`ADR:2026-11-12-mcp-turns-off-at-request-time` v3), while announcing via
  `SettingsChangeAnnouncer`.
- `PUT /v1/system/mcp/tools/policy` updates only `readOnly` and `disabledTools` on top of the
  latest stored `mcpConfiguration`, and `PUT /v1/system/mcp/config` preserves stored `readOnly`,
  `disabledTools`, `offeredTools`, and `extensions` whenever the request payload omits those fields
  (including saves from the general MCP settings form). The tool-policy body must carry a boolean
  `readOnly` (`400` otherwise); omitting `disabledTools` keeps the stored list.
- (v2) Detect lost updates with two independent version tokens (`McpConfigurationVersion`): the
  general settings (everything except `readOnly`/`disabledTools`) and the tool policy. `GET
  /mcp/config` returns the first, and `GET /mcp/tools/policy` and `GET /mcp/tools/status` return
  the second, as `ETag`. `GET /mcp/tools/policy` returns the *effective* policy, which includes
  deployment defaults when no row is stored yet and `/mcp/config` answers 404. The matching `PUT` accepts an
  optional `If-Match` and answers `412` when it is stale, checked inside the compare-and-set loop
  before any write. Without `If-Match`, `PUT /mcp/config` compares against the version it read when
  the request arrived, so clients that send no token keep working. The UI echoes the token and, on
  `412`, reloads and asks the user to re-apply. The tool panel reads the policy and its token in
  one response (`GET /mcp/tools/policy`) **before** the statuses (`/tools/status`), never in
  parallel. The statuses are then never older than the token, so a change saved in between answers
  `412` instead of being overwritten. Because the policy carries `disabledTools` entries for tools
  the panel does not list, the panel saves them back. Only the latest load may update the panel.
- (v2) CLI `adopt` builds `SettingsSourceService` with `McpConfigurationStore`, which is now a
  required collaborator, so every `mcpConfiguration` write path is audited.
- Insert a `ChangeEvent` (`entityType: mcpConfiguration`) in the same JDBI transaction as the
  winning settings write so audit failure rolls back the configuration change; exclude
  `mcpConfiguration` from `EventSubscription` alert matching (`AlertMatching.AUDIT_ONLY_ENTITY_TYPES`) and require global `AUDIT_LOGS`
  permission to query its audit entries. Unchanged writes, rejected requests, and losing CAS
  attempts emit no event. Redact URI credentials, query strings, and fragments from `baseUrl`,
  `originHeaderUri`, and `allowedOrigins` (fully masking invalid URIs).

## Consequences

Every committed change to MCP server or tool access policy is validated and attributable in Audit
Logs without leaking URI tokens or credentials, separate saves from the general MCP settings form
and the MCP tool controls panel never overwrite each other, a save based on a stale read of the same
panel is rejected instead of silently overwriting a newer one, and generic `/v1/system/settings`
compatibility (`McpAvailabilityIT`) is preserved.
