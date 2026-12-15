# MCP refuses a request from a browser origin that is not allowed

- **Status:** Accepted
- **Revisions:** v1 2026-12-15 (initial)
- **Deciders:** Vishnu Jain
- **Guard:** `OAuthHttpStatelessServerTransportProviderTest`
- **Related:** #37272

## Context

The Streamable HTTP transport says servers MUST validate the `Origin` header on every incoming
connection and answer an invalid one with 403, so a web page cannot use a visitor's browser
against a server it can reach (DNS rebinding). `/mcp` only used `Origin` to decide whether to add
CORS headers, then processed the request anyway. `originValidationEnabled` and `originHeaderUri`
existed in the MCP settings, but no code read them.

## Decision

- A POST to `/mcp` with an `Origin` header gets 403 and a JSON-RPC Invalid Request error unless the
  origin is in `allowedOrigins` (exact match) or is the server's own origin, taken from the MCP
  issuer with the default port left out. `"*"` in `allowedOrigins` lets every origin through, so a
  deployment that already set it keeps working; CORS headers still go only to listed origins. The
  check runs before authentication.
- A request without `Origin` passes: desktop, CLI and server-side clients (Claude, ChatGPT) do not
  send one, and the spec ties the check to browsers.
- The OAuth endpoints are not checked: their pages post from the server's own origin, and a token
  is useless to a page that cannot call `/mcp`.
- `originValidationEnabled` and `originHeaderUri` stay in the schema, marked as ignored. The schema
  has `additionalProperties: false`, so removing them would refuse stored settings that carry them.

## Consequences

A browser MCP client on an origin that is not listed, such as MCP Inspector on
`http://localhost:6274`, now gets 403 until an admin adds its origin to `allowedOrigins`.
