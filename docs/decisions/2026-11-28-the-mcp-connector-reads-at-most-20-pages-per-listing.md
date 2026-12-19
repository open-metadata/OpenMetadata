# The MCP connector reads at most 20 pages of each listing, and takes the SDK's check of each page

- **Status:** Accepted
- **Revisions:** v1 2026-11-28 (initial)
- **Deciders:** Vishnu Jain
- **Guard:** `test_mcp_client.py` (`test_a_server_that_never_stops_paging_is_read_up_to_the_cap`,
  `test_a_repeated_cursor_stops_the_listing`, `test_one_malformed_tool_fails_the_listing`)
- **Related:** open-metadata/openmetadata-collate#8705, #39223

## Context

The MCP ingestion connector moved from its own HTTP client to the official MCP Python SDK. Its own
client read only the first page of `tools/list`, `resources/list` and `prompts/list`. Following
`nextCursor` needs a stop: a server that keeps sending a new cursor would otherwise hold the
ingestion. Also, the SDK checks every page against its models, so one item that breaks the schema
(for example a tool with no `inputSchema`) fails the whole page. The old client kept every item it
received.

## Decision

- Each listing follows `nextCursor` for at most 20 pages, and stops at a cursor it has already
  followed. Reaching the cap logs a warning with the listing kind and the server.
- The SDK's check of each page stays. Skipping it needs the SDK's private request method, which a
  minor release can rename.
- Pages are returned as raw dicts, so the connector's converters read the protocol's camelCase
  keys as before.

## Consequences

- A server with more than 20 pages of one kind is ingested partly, with a warning in the log.
- A server that sends one malformed item gets that whole listing logged as a failure and ingested
  with none of that kind, until the server is fixed.
- The 20-page cap matches Collate's plugin tool discovery. Raise it only for a measured server that
  needs more.
