# MCP tool-call metrics are tagged by tool and outcome, never by user

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial)
- **Deciders:** Vishnu Jain
- **Guard:** `McpServerRequestContextTest` (asserts the tag keys of `mcp.tool.calls`)
- **Related:** #40868

## Context

`/mcp` is a plain Jetty servlet, so the Jersey request metrics never see it, and MCP published no
Prometheus metrics. Admins could not graph MCP traffic next to the rest of the server. Each label
value is its own series in Prometheus, and a deployment can have thousands of users.

## Decision

- Every authenticated call to a registered tool adds one to the counter `mcp.tool.calls`
  (`mcp_tool_calls_total`). A call that reached its tool is also timed by `mcp.tool.duration`
  (`mcp_tool_duration_seconds`, buckets `MetricUtils.LATENCY_SLA_BUCKETS`). A call that threw, or
  that read-only mode, a disabled tool or the rate limit refused, is counted but not timed: a
  refusal answers in no time and would pull the latency down while a client loops.
- Both carry exactly three tags of their own (next to the registry's common tags): `tool` (a registered tool name, since the SDK rejects an unknown
  name before any handler runs), `outcome` (`success` or `error`) and `error_category` (the usage
  row's `ErrorCategory`, or `none`).
- No user, client or token tag. Per-user detail stays in the usage rows.
- `McpServer.recordUsage` counts the call before the usage row and independently of it, so the
  counter includes calls the row skips. The timer wraps the tool call itself.

## Consequences

The series count is bounded by tools, outcomes and categories, not by users. Who called what is
answered from the usage rows, not Prometheus. A call to an unknown tool, or with a token that
fails authentication, is not counted. Refused calls show in the counter, under `AUTH` or
`RATE_LIMIT`, and not in the timer.
