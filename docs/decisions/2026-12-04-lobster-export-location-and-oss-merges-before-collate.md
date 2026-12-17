# Lobster reads exports from a local path, S3 or Azure Blob, and OSS merges before the Collate connector

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial) · v2 2026-12-16 (`exportConnection` renamed to `connection`, which also offers a Lobster database)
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

Every ingestion run executes the test connection first, under a per-step timeout of three minutes.
A step that reads every export would put the whole download inside that timeout. Reading even one
file would tie the test to the profile-export root `<datawizardprofile>`, which the Lobster
documentation never shows and which is confirmed on one Lobster 4.6 export only. OpenMetadata's
other file-based connectors (Datalake, S3, ADLS) also only list in their test connection.

## Decision

Lobster `exportConnection` is `oneOf` `s3Connection | adlsConnection | localExportPath`, and the
`LobsterConnection` entry in `ClassConverterFactory.NESTED_CONFIG_CONVERTERS` lists `S3Connection`,
`ADLSConnection` and `String` for it, so a nested secret is typed, masked and encrypted.

`testConnections/pipeline/lobster.json` declares one step, `CheckAccess`. It lists the location
(every configured S3 bucket) and fails when the location cannot be listed or holds no `.xml` file
that passes the export file filter. It reads no file: missing read permission, or a location that
holds only XML that is not a Lobster export, passes the test and fails the first ingestion run
before anything is written. A new step is declared here only after the Collate connector that
defines its check has merged.

This OSS change merges before the Collate connector, which imports the model generated from this
schema. `Lobster` stays in `ServiceUtilClassBase.unSupportedServices` and in the visual-regression
`excluded-connectors.json` fixture, because its source lives only in Collate.

## Consequences

Until Collate #9254 merges, a Lobster service validates and stores, but no connector reads it.
The test connection stays fast whatever the size of the location, at the cost of reporting read
and format problems only on the first run. Revisit the listing-only test when the profile-export
root is confirmed across Lobster versions and users need those problems reported before a run.
Moving the source to OpenMetadata would mean removing `Lobster` from `unSupportedServices` and the
exclusion fixture, and superseding this record.

## Amendment — 2026-12-16: one `connection` field, which also offers a Lobster database

ADR:2026-12-16-lobster-connection-also-offers-a-lobster-database renames `exportConnection` to
`connection` and adds `mssqlConnection` to its `oneOf`, so a service reads either the export
location or a Lobster database. The converter lists `S3Connection`, `ADLSConnection`,
`MssqlConnection` and `String`. `CheckAccess` lists whichever source is chosen.
`exportFileFilterPattern` is removed, so `CheckAccess` passes when the location holds any `.xml`
file. The merge order above still holds.
