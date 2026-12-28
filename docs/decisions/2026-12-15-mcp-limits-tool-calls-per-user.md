# MCP limits each user to 120 tool calls a minute on each server

- **Status:** Accepted
- **Revisions:** v1 2026-12-15 (initial)
- **Deciders:** Vishnu Jain
- **Guard:** `ToolCallLimiterTest`, `McpReadOnlyModeTest`
- **Related:** #37272

## Context

The MCP tools spec says servers MUST rate limit tool invocations. Only the OAuth token and
registration endpoints were limited; one token could run search, lineage and graph tools as fast
as a client could send them.

## Decision

- `mcpConfiguration.toolCallsPerMinute`, default 120, caps the tool calls one user makes in a
  one-minute window that starts at their first call. 0 turns the limit off. A deployment whose MCP
  settings come from the environment sets it with `MCP_TOOL_CALLS_PER_MINUTE`.
- The user is the one the call acts as: an impersonated call counts against the impersonated user,
  not the bot.
- A call over the limit is not run. It answers as a tool error with `statusCode` 429 and a message
  saying when to retry, and is recorded in usage as `RATE_LIMIT`. Calls refused by read-only mode
  or a disabled tool do not count.
- Counts are kept in each server's memory for at most 10,000 users. A cluster of N servers allows
  N times the limit, and an evicted user starts a fresh window. A shared counter was not worth a
  new store for a limit that guards against runaway clients, not a billing boundary.
- 120 is two calls a second sustained, well above what an agent session makes; a long research
  turn makes tens of calls.

## Consequences

An agent that loops on tools gets told to slow down instead of loading the search and graph
backends. Admins can raise or remove the limit without a restart. The limit is on for existing
deployments too, since their stored settings lack the field and take the default. The integration
tests turn it off (`TestSuiteBootstrap.configureMcp`): their parallel classes share one server and
mostly one admin user.
