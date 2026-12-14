# The Hive client is HiveServer2, and a configured metastore serves only metadata extraction

- **Status:** Accepted
- **Revisions:** v1 2026-12-14 (initial)
- **Deciders:** Sai Harsha Vinay Kudikala
- **Guard:** `HiveUnitTest.test_get_client_with_mysql_connection_object`,
  `HiveUnitTest.test_hive_source_extracts_and_validates_only_the_metastore`,
  `HiveUnitTest.test_test_connection_validates_both_engines`,
  `HiveUnitTest.test_test_connection_automation_workflow_validates_only_hiveserver2`
- **Related:** #40602, #40606

## Context

A Hive service can be configured with a metastore database connection alongside HiveServer2.
The metastore holds the catalog, so metadata extraction reads it in bulk; the tables themselves
live behind HiveServer2. Before this change, configuring a metastore replaced the connection's
default client entirely, so profiler and data-quality queries, which read table data, ran
against the catalog database instead of HiveServer2.

## Decision

- `HiveConnection.client` is always the HiveServer2 engine. Profiler, data quality and every
  other data-plane consumer of `client` query HiveServer2, whether or not a metastore is
  configured.
- The metastore engine is exposed separately as `HiveConnection.metastore_client` and is used
  only for metadata extraction: `HiveSource` selects it through the
  `CommonDbSourceService._select_engine` override, falling back to the default client when no
  metastore is configured.
- Test-connection validation follows the engine each caller actually uses. Metadata ingestion
  (`HiveSource.test_connection`) validates only the metastore when one is configured, so it
  does not depend on HiveServer2. The UI automation path validates only HiveServer2, because
  its results are persisted per run and a second validation run would overwrite the HiveServer2
  steps; validating the metastore there needs definition steps of its own. Every other caller
  of `HiveConnection.test_connection` validates both engines, so a green result for one cannot
  hide a broken other.

## Consequences

- Configuring a metastore no longer changes where data-plane queries run; it only changes
  where metadata extraction reads from.
- A Hive deployment with a metastore has two live endpoints, and each is validated by the
  caller that depends on it. The UI test connection does not yet prove the metastore works;
  revisit when the metastore gets its own test-connection definition steps.
- A new consumer must choose its engine explicitly: `client` for table data,
  `metastore_client` for catalog reads. Defaulting a catalog reader to `client`, or a
  data-plane reader to the metastore, reintroduces the original bug.
