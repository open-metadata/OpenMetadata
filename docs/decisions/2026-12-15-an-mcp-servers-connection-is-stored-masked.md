# An MCP server's connection is stored masked

- **Status:** Accepted
- **Revisions:** v1 2026-12-15 (initial)
- **Deciders:** Vishnu Jain, pmbrull
- **Guard:** `McpServerRepositoryTest#testPrepareMasksConnectionConfig`, `McpServerConnectionMaskMigrationTest`, `McpServerResourceIT#testCopyOutOfTheConnectionCarriesOnlyTheMask`, `McpServerConnectionMaskMigrationIT`, `ChangeRequestResourceIT#mcpApprovalKeepsTheConnectionMaskedFromProposalToApproval`, `test_mcp_metadata.py`
- **Related:** ADR:2026-10-20-mcp-responses-mask-stored-credentials

## Context

An MCP server in the catalog records how a client starts or reaches it: `connectionConfig` with its
command, arguments, environment and URL. The MCP connector copies these from client configuration
files (Claude Desktop, VS Code), so `env` holds tokens such as `GITHUB_TOKEN`, and arguments and URLs
can carry keys too. They were saved as sent and masked on every read. Nothing uses them once saved:
the connector reads its servers from the files or its own service connection, and a plugin is set up
on its own in AI Studio. A saved value can still be moved somewhere a read does not mask, for example
by a JSON Patch `copy` into `description`.

## Decision

- `McpServerRepository.prepare` masks the connection before every save, with the masker reads already
  use: each `env` value, each argument and the URL become `*********`. Names, the command, the working
  directory, the timeout and the retries stay. Create, PUT, PATCH, bulk edits and approved changes all
  pass through it, before the change is recorded.
- The 2.2.0 migration step `maskStoredMcpServerConnections` masks servers saved before, their
  versions in `entity_extension`, and the connection values their change descriptions recorded.
- The MCP connector sends `env` names with masked values, so the values do not leave the host it runs
  on.

## Consequences

Once the migration has run, a copy, a failed patch or any other read of a stored server can only
return the mask. A row still saved in plaintext, which only a server older than 2.2.0 could write
during an upgrade, keeps its old values in the change it records on its next save. An edit that
sends a masked value back stores the mask, which is what is stored already. The URL is hidden from
the catalog, as it already was from every read; showing its host would be a change to the masker.
A change request is staged from the masked entity, so a new one holds only the mask; one pending
from before the upgrade keeps the values it proposed, masked on read.
