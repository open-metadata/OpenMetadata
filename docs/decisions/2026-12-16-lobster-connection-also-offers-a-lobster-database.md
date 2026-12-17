# The Lobster connection reads one source: an export location or a Lobster database

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** Akash Verma
- **Guard:** `LobsterConnectionClassConverterTest`; `NestedSecretConverterCoverageTest`; Collate
  `test_lobster_connection.py`
- **Related:** ADR:2026-12-04-lobster-export-location-and-oss-merges-before-collate

## Context

The connector read only the XML exports Lobster writes to a local folder, S3 or Azure Blob, so it
had no run history and needed an export job set up in Lobster. Lobster_data also keeps its profiles
and its job log in a database, which the Collate connector can read instead.

## Decision

`lobsterConnection.json` has one required field, `connection`, as Airflow does: a `oneOf` of
`s3Connection | adlsConnection | localExportPath | mssqlConnection`. A service reads one source.
The field was `exportConnection`; it is renamed while Lobster is in no OpenMetadata or Collate
release, so no stored service is migrated. The `LobsterConnection` entry of
`ClassConverterFactory`, a `NestedConfigClassConverter`, lists the four classes, so the database
password and its `sslConfig` are typed, masked and encrypted.

Each object option of `connection` sets `additionalProperties: false`, has its own `type` default
and requires a field that no other option has: `awsConfig` for S3, `credentials` for Azure Blob and
`database` for the Lobster database. The local path is a plain string. So a payload matches exactly
one option, both in the schema's `oneOf` and in the converter, which takes the first class in its
list that accepts the payload; a database payload can never be typed as a storage class. An option
added later must keep this rule.

What the connector reads from the database is decided and recorded with the connector, in Collate.
Run history is read only from the database, inside the pipeline source config's
`statusLookbackDays`; there is no separate switch. There is no export file filter: every `.xml`
file in an export location is read, so the location must hold only Lobster exports. Profiles are
chosen with `pipelineFilterPattern` from either source; the connection carries it as the default
for a new metadata agent, like other pipeline connections.

The test connection keeps its one mandatory step, `CheckAccess`, which lists the chosen source:
the `.xml` files of the export location, or the profiles in the database. No step is declared for
run history: a missing grant is reported in the run status, and a new step would have to merge in
both repositories at once.

## Consequences

A profile export and a QuickReport can no longer be combined with a database in one service; the
database holds no QuickReport, so a database service gives the same result as an export-only
location. The OpenMetadata change breaks Collate `main`, whose connector reads `exportConnection`,
until the matching Collate change merges, so the two merge back to back. Only SQL Server is offered
today; another database engine adds a class to the `oneOf` and to the converter list.
