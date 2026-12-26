# MCP reads a refused request's body, up to 64 KB, before it answers

- **Status:** Accepted
- **Revisions:** v1 2026-12-25 (initial)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `McpOAuthIT.refusedRequestLeavesItsConnectionUsable`
- **Related:** ADR:2026-11-02-mcp-request-bodies-are-bounded-before-parsing,
  ADR:2026-11-12-mcp-registration-policy-and-admin-revocation

## Context

The `/mcp` routes answered a request they refused without reading the body: no or a bad token, an
unlisted origin, a wrong `Content-Type` or `Accept`, registration off or over its rate, MCP off.
When the body had not arrived yet, Jetty closed the connection after the answer without saying so,
and a client that keeps connections alive got no response to its next request.

## Decision

Every refusal calls `skipBody` first: the body is read and dropped before the answer, up to 64 KB,
the limit client registration already has. Sending `Connection: close` instead was tried and
rejected: the server then closes with the body unread, and the client can get a connection reset.

## Consequences

The connection stays usable after a refusal. An unauthenticated caller can make the server read up
to 64 KB, and one that never sends its body holds its request until the connection times out. The
connection of a request with a larger body may still close as before.
