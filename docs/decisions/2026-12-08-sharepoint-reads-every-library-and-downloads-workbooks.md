# SharePoint reads every library of a site and downloads workbooks to read their sheets, and OSS merges before the Collate connector

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial)
- **Deciders:** Akash Verma
- **Guard:** Collate `ingestion-extension/tests/unit/topology/drive/sharepoint/test_sharepoint.py` (`test_every_definition_step_has_a_check`, `test_drive_id_limits_ingestion_to_that_library`, `test_oversized_workbook_is_not_downloaded`); merge-order review
- **Related:** [OpenMetadata #40101](https://github.com/open-metadata/OpenMetadata/pull/40101), [Collate #9438](https://github.com/open-metadata/openmetadata-collate/pull/9438), ADR:2026-11-02-ssis-package-storage-accepts-adls-and-oss-merges-before-collate

## Context

The SharePoint drive connector signs in as an Azure AD application (client credentials) and reads
one site through Microsoft Graph v1.0. Its ingestion source lives only in Collate. Its connection
schema and test-connection definition live here, so the two repositories must agree on what an
empty `driveId` means and on the test-connection step names.

Microsoft Graph's v1.0 permission tables mark two calls as unsupported for application
permissions:

- `GET /sites/{id}/drive`, the site's default document library. `GET /sites/{id}/drives`, every
  library of the site, supports them.
- The Excel workbook API (`workbook/worksheets`, `usedRange`, `createSession`). Downloading a
  file's content (`/content`) supports them.

## Decision

- An empty `driveId` ingests every document library returned by `GET /sites/{id}/drives`. A set
  `driveId` ingests that library only, and the test connection fails when the site has no library
  with that id.
- Worksheets and their columns come from downloading the `.xlsx`/`.xlsm` file and reading it with
  openpyxl in read-only mode: the header row plus at most 100 rows for type inference. A workbook
  larger than 50 MB, by the `size` Graph reports before the download, is ingested as a spreadsheet
  without worksheets. Legacy `.xls` files are ingested as files.
- A spreadsheet's `name` is `<driveId>.<itemId>`, because Graph item ids are unique only within
  their drive; its display name is the file name.
- `testConnections/drive/sharePoint.json` declares `GetSite`, `GetDrives` and `ListItems`. The one
  application permission the connector needs is `Sites.Read.All`.
- This OSS change merges before the Collate connector. `SharePoint` stays in
  `ServiceUtilClassBase.unSupportedServices` and in the visual-regression `excluded-connectors.json`
  fixture, because its source lives only in Collate.

## Consequences

A site with many libraries is ingested whole unless `driveId` or the directory filter narrows it.
Each workbook is downloaded once per run, so the 50 MB cap bounds both memory and transfer. If
Microsoft adds application permissions to the Excel workbook API, reading sheets through it would
avoid the download, and this record would be superseded. Moving the source to OpenMetadata would
mean removing `SharePoint` from `unSupportedServices` and the exclusion fixture, and superseding
this record.
