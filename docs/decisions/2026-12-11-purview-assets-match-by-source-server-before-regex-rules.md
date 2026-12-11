# Purview assets match by source server before regex rules

- **Status:** Accepted
- **Revisions:** v1 2026-12-11 (initial)
- **Deciders:** Ingestion maintainers
- **Guard:** the Purview connector's matcher tests in Collate (`test_asset_mapper.py`); `ConnectionObjectFieldTemplate.test.tsx` for the Advanced Config divider
- **Related:** open-metadata/openmetadata-collate#9338, #40361, ADR:2026-12-10-purview-migration-content-is-gated-per-type-defaulting-on

## Context

The Purview connection matched every Purview asset to an existing OpenMetadata asset through
`assetMappings`: one regular-expression rule per Purview type and source, each with an FQN
template. Two sources needed five near-identical rules, and a user had to know Python named groups
and Purview's name formats to write them. With no rules, nothing matched and the run still
succeeded.

Every Purview qualified name starts with its source server (`mssql://<server>/…`,
`redshift://<server>/…`), and an OpenMetadata database service stores the same server in
`hostPort`. Purview does not attach the registered data source name to an asset, and reading the
data source list needs a further Purview role, so the server is the identifier both sides share.

## Decision

- `sourceMappings` is an optional map of Purview source server to OpenMetadata service name. A key
  may be a bare host, `host:port` or a full Purview qualified name; the connector compares hosts
  without scheme, port or case.
- `assetMappings` stays, titled Advanced Asset Mappings and shown in Advanced Config. A rule for a
  Purview type replaces the built-in matching for that type, so existing configurations keep their
  behavior. `targetFqnTemplate` defaults to `{service}.{database}.{schema}.{table}`.
- The connector, in Collate, reads the types it knows (Azure SQL and Redshift so far) from their
  qualified names. A server without a source mapping matches the one database service of a fitting
  type on it; none or several are reported with the server to pin, never guessed.

## Consequences

- A Purview tenant whose sources are all known types and each have one service needs no mapping.
- Two services on one server need one source mapping row.
- Supporting another source type is a connector change; until then it needs an advanced mapping.
