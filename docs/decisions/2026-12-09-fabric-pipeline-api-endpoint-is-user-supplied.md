# The Fabric pipeline connector calls the API endpoint the user configures, not a host it derives

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** Akash Verma
- **Guard:** Collate
  `ingestion-extension/tests/unit/topology/pipeline/test_microsoft_fabric_pipeline.py::TestMicrosoftFabricPipelineClient::test_client_calls_the_configured_api_endpoint`
- **Related:** [OpenMetadata #40215](https://github.com/open-metadata/OpenMetadata/pull/40215),
  [Collate #9498](https://github.com/open-metadata/openmetadata-collate/pull/9498),
  [Collate #9486](https://github.com/open-metadata/openmetadata-collate/issues/9486)

## Context

A Fabric workspace with workspace-level private link and inbound public access blocked rejects
calls to `https://api.fabric.microsoft.com` with `403 RequestDeniedByInboundPolicy`
([Microsoft docs](https://learn.microsoft.com/en-us/fabric/security/security-workspace-level-private-links-overview)).
It accepts only its own host,
`https://{workspaceId without dashes}.z{first two characters of workspaceId}.w.api.fabric.microsoft.com`.
The pipeline connector had the public host hardcoded, so it could not reach such a workspace.

Two shapes were possible: a toggle that derives the private link host from `workspaceId`, or a
free-text API endpoint field.

## Decision

`microsoftFabricPipelineConnection` has an optional `apiEndpoint` string with no schema default.
When it is unset, the connector uses `https://api.fabric.microsoft.com`. The value is the REST base
URL without a version path. The connector removes a trailing `/` and a trailing `/v1`, appends
`/v1/...`, and sends every Fabric REST call there, including long-running-operation polls. The
connector does not build the private link host itself. The OAuth token scope stays
`https://api.fabric.microsoft.com/.default` whatever the endpoint is.

## Consequences

- Existing services need no migration: a stored connection without the field reads as the
  public host.
- The same field covers any other host (a proxy, another cloud) without a schema change.
- The user must type the private link host correctly. A wrong host fails as a connection error,
  so the connector docs link to Microsoft's description of the host format.
- An ingestion runner older than this field rejects a connection that carries it
  (`additionalProperties: false`). The field has no schema default, so the server and the form
  do not write it onto connections that never set it, and those keep working on an older hybrid
  runner. Upgrade a hybrid runner with the server before setting the field.
- Revisit by adding a derived-host toggle if users keep getting the host wrong.
