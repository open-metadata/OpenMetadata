# An MCP server's connection is stored masked

- **Status:** Accepted
- **Revisions:** v1 2026-12-15 (initial) · v2 2026-12-21 (the step runs in 2.1.3)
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
return the mask. A row still in plaintext, written by an older server during an upgrade or served
from the entity cache kept across it (a PUT reads its original through the cache), is rewritten
masked on its next save, even one that changes nothing else: the save compares the connection as
stored, so it records a change, and both that change and the previous version hold only the mask.
An edit that sends a masked value back stores the mask, which is what is stored already.

The step is one-way. The values it masks, harmless parts such as the package in `args` or the URL's
host included, no longer exist anywhere, so showing any of them later, even to admins, is not
possible for servers saved before; only servers ingested again after such a change would have
them.

A change request is staged from the masked entity, so a new one holds only the mask; one pending
from before the upgrade keeps the values it proposed, masked on read, and is masked when approved.
Change events written before the masking that runs on every change event keep their values, masked
on read; the step leaves that table alone, which is large and has no index to find these rows, and
its old rows age out.

## Amendment v2 (2026-12-21): the step runs in 2.1.3

The fix ships in 2.1.3, so `maskStoredMcpServerConnections` moves from `v220` to a `v213` that main
carries too, with an empty `native/2.1.3`, as it carries 2.1.0 to 2.1.2. Without that folder, a
database that ran 2.1.3 fails the 2.2 migration validation ("Unexpected executed migrations
[2.1.3]"), and its class is needed because a native version is loaded by name. A database that ran
the step in 2.1.3 does not run it again in 2.2; one that ran it in an earlier 2.2.0 build runs it
once more, which changes nothing, since the step skips values that are already the mask.
