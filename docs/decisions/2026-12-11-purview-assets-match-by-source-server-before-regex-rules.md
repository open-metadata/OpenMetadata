# Purview assets match by source server before regex rules

- **Status:** Accepted
- **Revisions:** v1 2026-12-11 (initial); v2 2026-12-11 (a list of target services replaces the server-to-service map)
- **Deciders:** Ingestion maintainers
- **Guard:** the Purview connector's matcher tests (`ingestion/tests/unit/topology/metadata/purview/test_asset_mapper.py`); `ConnectionObjectFieldTemplate.test.tsx` for the Advanced Config divider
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

- `targetServices` is an optional list of the OpenMetadata services Purview's assets belong to,
  each `{service, purviewServer?}`. Empty means every service is a candidate. The connector reads
  how each candidate names its source from its connection (`hostPort` host, Snowflake account,
  Data Factory name, storage account) and matches a Purview name to the one candidate of a fitting
  type naming the same source, compared without scheme, port, case or a private-endpoint label.
  Users enter service names they already know, not Purview server strings, and listing one of two
  services on a shared server chooses it.
- `purviewServer` pins a listed service to the source Purview names, for a private endpoint, an
  alias, or a source whose Purview names carry nothing the connection holds (a Databricks
  metastore id). It replaces the earlier server-to-service map, which said the same thing from the
  other side.
- `assetMappings` stays, titled Advanced Asset Mappings and shown in Advanced Config. A rule for a
  Purview type replaces the built-in matching for that type, so existing configurations keep their
  behavior. `targetFqnTemplate` defaults to `{service}.{database}.{schema}.{table}`.
- The connector reads the types it knows from their qualified names, using the
  patterns Purview publishes in its own type definitions. None or several candidates are
  reported, never guessed.

## Consequences

- A Purview tenant whose sources each have one service needs no configuration; one with two
  services on a source lists the right one.
- Supporting another source type is a connector change; until then it needs an advanced mapping.
