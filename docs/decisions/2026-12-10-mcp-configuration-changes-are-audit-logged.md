# MCP configuration changes are written to Audit Logs directly, not as change events

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** Nam Huynh
- **Guard:** `McpConfigurationAuditTest`, `McpConfigurationAuditIT`, `ConfigSourceIT#adoptingTheMcpDeploymentValueIsAuditLogged`
- **Related:** #39217, ADR:2026-11-12-mcp-turns-off-at-request-time, ADR:2026-11-05-mcp-admins-can-disable-single-tools

## Context

`mcpConfiguration` turns MCP on and off, sets read-only mode, disables single tools, and holds the
OAuth origins and redirect rules. It is a setting, not an entity, so saving it emitted no change
event and left nothing in Audit Logs: there was no record of who turned a tool off or opened an
origin.

Emitting a `ChangeEvent` into `change_event` would reach Audit Logs through `AuditLogConsumer`, but
every event subscription reads that table too. Alert matching and its domain filters assume the
event's `entityType` is a registered entity, so a setting there needs its own exclusions.

## Decision

- `SystemResource` reads the stored `mcpConfiguration` before and after each write that can change
  it: `PUT /v1/system/mcp/config`, `PUT /v1/system/settings`, `PATCH /v1/system/settings/{name}`
  and `POST /v1/system/settings/source/{configType}/adopt`. When they differ,
  `McpConfigurationAudit` writes one entry through `AuditLogRepository.write`, the path login and
  logout events already take. Nothing goes to `change_event`, so event subscriptions never see it.
- The entry has `entityType` and `entityFQN` `mcpConfiguration`, a stable `entityId` derived from
  that name, the caller as `userName`, and `ENTITY_CREATED` for the first save or `ENTITY_UPDATED`
  after it. Its `changeDescription` lists each changed field. `disabledTools`, `offeredTools` and
  `allowedRedirectHosts` are sets where a missing list means an empty one, so they list the members
  added and removed, and a reordered or missing-versus-empty set is not a change.
- `baseUrl`, `originHeaderUri` and `allowedOrigins` keep only scheme, host, port and path; a value
  that is not a URI with a host is masked whole. Secret fields are masked as in any masked JSON.
- A save that changes nothing, and a write that throws, write no entry.
- The setting is already stored when the entry is written, so the audit never fails the request. A
  read of the stored value that fails (not one that finds no row) skips the entry and logs why,
  rather than describing a create or a delete that did not happen. So does a server without an audit
  log. Writing the entry cannot fail the request either: `AuditLogRepository.write` logs and drops
  its own failures.
- `AuditLogResource` authorizes an `entityType` that is not a registered entity with the audit-log
  permission, so these entries can be filtered by `entityType`, `entityFQN` or `serviceName`.

## Consequences

Every saved change to MCP access policy is attributable in Audit Logs without leaking URI
credentials or tokens, and event subscriptions are unchanged.

The entry is written after the setting is saved, not in the same transaction, and the before value
is a separate read: if the audit read or write fails the change stands without an entry (the
failure is logged), and two concurrent saves can each describe their change against the same before value.
Closing those gaps means moving every `mcpConfiguration` write behind one compare-and-set store
that writes the entry in its transaction; revisit if Audit Logs must be complete for compliance.
