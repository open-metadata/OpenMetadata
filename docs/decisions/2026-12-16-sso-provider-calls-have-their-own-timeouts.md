# Calls to the SSO identity provider use pac4j's default timeouts, not the MCP settings

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** Adrià Manero
- **Guard:** `AuthenticationCodeFlowHandlerTest`
  (`buildOidcClient_keepsDefaultProviderTimeoutsWhateverMcpSays`)
- **Related:** #25391, #38951, #40765

## Context
`AuthenticationCodeFlowHandler.buildOidcClient` builds the OIDC client for every confidential
sign-in, token refresh, Test Login and the MCP public client. Since #25391 it set the client's
connect and read timeouts from `mcpConfiguration.connectTimeout` and `readTimeout`, which default
to 30000 ms. Since #38951 every deployment carries an `mcpConfiguration` block, so every call that
client makes to the identity provider (discovery document, token redemption and refresh) waited up
to 30 s to connect and 30 s for an answer. A provider that hangs held a server thread and the
user's browser that long, and changing an MCP setting silently changed browser sign-in. Nothing
else read the two MCP fields. Signing keys are not fetched by this client: `IdentityProviderKeys`
downloads them with its own limits (`KeySetFetchPolicy.DEFAULT`), which this record leaves alone.

## Decision
- `buildOidcClient` sets no timeouts, so pac4j's defaults apply: 500 ms to connect and 5000 ms to
  read (`HttpConstants.DEFAULT_CONNECT_TIMEOUT` and `DEFAULT_READ_TIMEOUT` in pac4j 6.6.1). This is
  how OpenMetadata ran before #25391.
- There is no setting for these timeouts. Before #25391 there was none and none was asked for;
  adding one would be configuration nobody needs.
- `mcpConfiguration.connectTimeout` and `readTimeout` stay in the schema so stored settings and
  YAML files still load, are marked `[DEPRECATED: ignored]`, and are read by nothing. No migration.

## Consequences
Each discovery, token or refresh call to a slow or unreachable identity provider now fails within
about 5.5 s instead of 60 s. That bounds each call, not a whole sign-in, which can make several.
MCP settings no longer affect sign-in. An administrator whose provider routinely needs longer than
5 s cannot raise the limit. Revisit if sign-ins against healthy providers time out in practice.
