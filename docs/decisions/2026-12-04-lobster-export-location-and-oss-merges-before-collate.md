# Lobster reads exports from a local path, S3 or Azure Blob, and OSS merges before the Collate connector

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** Akash Verma
- **Guard:** `LobsterConnectionClassConverterTest`; `NestedSecretConverterCoverageTest`; Collate `test_lobster_connection.py::TestChecks::test_every_definition_step_has_a_check`; merge-order review
- **Related:** [OpenMetadata #39701](https://github.com/open-metadata/OpenMetadata/pull/39701), [Collate #9254](https://github.com/open-metadata/openmetadata-collate/pull/9254), ADR:2026-11-02-ssis-package-storage-accepts-adls-and-oss-merges-before-collate

## Context

The Lobster connector reads the QuickReport and ExportProfiles XML files that Lobster_data writes.
Its ingestion source lives only in Collate. Its connection schema, secret converter and
test-connection definition live here, so the two repositories must agree on the
`PipelineServiceType` value `Lobster`, the `exportConnection` shape and the test-connection step
names.

Lobster runs on `TestConnectionRunner`. A declared step with no matching `@check` is reported as
`Skipped` (`NotImplemented`) rather than failing, so a step-name mismatch between the two
repositories hides a check instead of breaking the test connection.

## Decision

Lobster `exportConnection` is `oneOf` `s3Connection | adlsConnection | localExportPath`, and
`LobsterConnectionClassConverter` lists `S3Connection`, `ADLSConnection` and `String` so a nested
secret is typed, masked and encrypted. `testConnections/pipeline/lobster.json` declares only steps
the Collate connector implements (`CheckAccess`, `GetPipelines`); a new step is declared here only
after the connector that defines its check has merged.

This OSS change merges before the Collate connector, which imports the model generated from this
schema. `Lobster` stays in `ServiceUtilClassBase.unSupportedServices` and in the visual-regression
`excluded-connectors.json` fixture, because its source lives only in Collate.

## Consequences

Until Collate #9254 merges, a Lobster service validates and stores, but no connector reads it.
Moving the source to OpenMetadata would mean removing `Lobster` from `unSupportedServices` and the
exclusion fixture, and superseding this record.
