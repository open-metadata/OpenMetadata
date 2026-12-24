# The Hive client is HiveServer2, and a configured metastore serves only metadata extraction

- **Status:** Accepted
- **Revisions:** v1 2026-12-14 (initial); v2 2026-12-24 (test-connection validation per caller:
  lineage metastore-only, profiler HiveServer2-only, UI both engines in one run)
- **Deciders:** Sai Harsha Vinay Kudikala
- **Guard:** `HiveUnitTest.test_get_client_with_mysql_connection_object`,
  `HiveUnitTest.test_hive_source_extracts_and_validates_only_the_metastore`,
  `HiveUnitTest.test_test_connection_without_automation_workflow_validates_only_hiveserver2`,
  `HiveUnitTest.test_test_connection_automation_workflow_validates_both_engines_in_one_run`,
  `HiveUnitTest.test_hive_lineage_validates_only_the_metastore`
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
  (`HiveSource.test_connection`) and lineage ingestion (`HiveLineageSource.test_connection`,
  which reads view definitions from OpenMetadata) validate only the metastore when one is
  configured, so neither depends on HiveServer2. Callers of `HiveConnection.test_connection`
  without an automation workflow (profiler, auto-classification) validate only HiveServer2,
  the engine they read table data from, so they do not depend on the metastore. The UI
  automation path validates both: its results are persisted per run and a second validation
  run would overwrite the first run's steps, so each definition step runs on HiveServer2 and
  then on the metastore inside the single saved run, with metastore errors prefixed
  `Hive metastore:` and the metastore engine built inside the step so a build failure fails
  that step instead of the run.

## Consequences

- Configuring a metastore no longer changes where data-plane queries run; it only changes
  where metadata extraction reads from.
- A Hive deployment with a metastore has two live endpoints, and each is validated by the
  caller that depends on it: metadata and lineage ingestion prove the metastore, profiler and
  auto-classification prove HiveServer2, and the UI test connection checks both in one saved
  run, so a wrong metastore password fails the UI test instead of surfacing at the next
  metadata ingestion. Within a UI step HiveServer2 runs first, so its failure skips the
  metastore for that step, and both engines share the run's single timeout budget.
- A new consumer must choose its engine explicitly: `client` for table data,
  `metastore_client` for catalog reads. Defaulting a catalog reader to `client`, or a
  data-plane reader to the metastore, reintroduces the original bug.
