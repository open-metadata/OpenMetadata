# Calls to the SSO identity provider use fixed timeouts, not the MCP settings

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** Adrià Manero
- **Guard:** `AuthenticationCodeFlowHandlerTest` (`buildOidcClient_usesFixedProviderTimeouts`),
  `McpTimeoutFieldsMigrationIT`
- **Related:** #25391, #38951, #40765

## Context
`AuthenticationCodeFlowHandler.buildOidcClient` builds the OIDC client for every confidential
sign-in, token refresh, Test Login and the MCP public client. Since #25391 (first shipped in 1.13.0)
it set the client's connect and read timeouts from `mcpConfiguration.connectTimeout` and
`readTimeout`, which default to 30000 ms. Any deployment with a stored MCP setting got those 30 s,
and since #38951 every deployment carries an `mcpConfiguration` block, so every call that client
makes to the identity provider (discovery document, token redemption and refresh) waited up to
30 s to connect and 30 s for an answer. A provider that hangs held a server thread and the user's
browser that long, and changing an MCP setting silently changed browser sign-in. Nothing else read
the two MCP fields, and the MCP settings page never offered them: they could only be set through
the API or YAML. Signing keys are not fetched by
this client: `IdentityProviderKeys` downloads them with its own limits (`KeySetFetchPolicy.DEFAULT`),
which this record leaves alone.

## Decision
- `buildOidcClient` sets a fixed 5000 ms connect timeout
  (`AuthenticationCodeFlowHandler.PROVIDER_CONNECT_TIMEOUT_MILLIS`) and keeps pac4j's 5000 ms read
  timeout (`HttpConstants.DEFAULT_READ_TIMEOUT` in pac4j 6.6.1). pac4j's 500 ms connect default,
  which OpenMetadata used before #25391, is tight for a provider reached through a proxy or in
  another region, and deployments on 1.13 or later may have come to rely on a longer connect.
- There is no setting for these timeouts. Before #25391 there was none and none was asked for;
  adding one would be configuration nobody needs.
- `mcpConfiguration.connectTimeout` and `readTimeout` are removed from the schema rather than left
  deprecated, since nothing reads them. Stored MCP settings carry both fields (the generated class
  wrote its defaults), they are read back with the strict mapper and the schema forbids unknown
  properties, so the 2.2.0 migration strips them from the stored setting and from its
  `deployment_snapshot` (`values`, and `meta.previousStored`, which is written back when the
  setting leaves ENV mode). Where the snapshot's `appliedJsonHash` matched the stored value it gets
  the new value's hash. `McpTimeoutFieldsMigrationIT` runs the statement on both databases.
- A YAML file or API request that still sets either field is rejected after the upgrade, as for
  any unknown property. Neither field was ever editable from the UI.
- Not for a patch release: the removal breaks such YAML files and API calls, so a backport of the
  timeout change alone keeps the fields, deprecated and ignored.

## Consequences
Each discovery, token or refresh call to a slow or unreachable identity provider now fails within
about 10 s instead of 60 s. That bounds each call, not a whole sign-in, which can make several.
MCP settings no longer affect sign-in. An administrator whose provider routinely needs longer than
5 s to connect or to answer cannot raise the limit. Revisit if sign-ins against healthy providers
time out in practice.
