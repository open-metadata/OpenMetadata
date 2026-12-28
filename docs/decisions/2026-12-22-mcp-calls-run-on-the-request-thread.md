# MCP calls run on the request thread

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `McpReadOnlyModeTest.toolsListChecksEveryToolOnTheRequestThread`
- **Related:** #41413, reactor/reactor-core#4459

## Context

By default the MCP Java SDK moves each synchronous callback to a Reactor worker thread, including
the filter that decides which tools `tools/list` shows. It collects the filter's answers with
`Flux.filterWhen`, which has an open race (reactor/reactor-core#4459): when an answer arrives while
another thread is draining the queue, the next item is discarded without an error. A client could
get a list with a tool missing. `McpReadOnlyModeTest` failed in CI with an empty list, which matches
the race.

## Decision

`McpServer.buildServer` sets `immediateExecution(true)`, so tool filters and tool, prompt and
resource callbacks run on the servlet thread that received the request.

The SDK has one switch for all callbacks; the filter cannot be changed alone. Our transport is
blocking and already held the request thread until the callback finished, so the second thread
bought nothing.

## Consequences

- `tools/list` cannot lose a tool to the race, and a call uses one thread instead of two.
- MCP calls in progress are bounded by the server's request threads, no longer also by Reactor's
  worker pool.
- Callbacks share threads with other requests, so each must start and end with clean per-request
  state. `McpServer.runCallback` does this; a callback registered without it would leak state.
- A non-blocking transport must not use this setting. Revisit it if the transport changes, or once
  the Reactor fix ships and there is a reason to move the callbacks back.
