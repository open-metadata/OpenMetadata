# SharePoint reads every library of a site and downloads workbooks to read their sheets, and OSS merges before the Collate connector

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial) · v2 2026-12-16 (the metadata sink sends directories one at a time)
- **Deciders:** Akash Verma
- **Guard:** Collate `ingestion-extension/tests/unit/topology/drive/sharepoint/test_sharepoint.py` (`test_every_definition_step_has_a_check`, `test_drive_id_limits_ingestion_to_that_library`, `test_oversized_workbook_is_not_downloaded`, `test_site_is_the_top_directory`, `test_root_site_is_named_after_its_host`, `test_csv_download_stops_at_the_byte_limit_and_drops_the_cut_line`,
  `test_descriptions_come_from_the_site_the_library_and_the_description_column`,
  `test_file_type_follows_the_extension`, `test_files_carry_checksum_and_version_and_workbooks_their_version`,
  `test_worksheet_id_is_the_sheet_id_excel_keeps_across_moves`, `test_legacy_xls_is_a_spreadsheet`,
  `test_stale_worksheets_are_reconciled_across_the_service`); `ingestion/tests/unit/test_sink_directory_parents.py`;
  merge-order review
- **Related:** [OpenMetadata #40101](https://github.com/open-metadata/OpenMetadata/pull/40101), [Collate #9438](https://github.com/open-metadata/openmetadata-collate/pull/9438), ADR:2026-11-02-ssis-package-storage-accepts-adls-and-oss-merges-before-collate

## Context

The SharePoint drive connector signs in as an Azure AD application (client credentials) and reads
one site through Microsoft Graph v1.0. Its ingestion source lives only in Collate. Its connection
schema and test-connection definition live here, so the two repositories must agree on what an
empty `driveId` means and on the test-connection step names.

Microsoft Graph's v1.0 permission tables mark the Excel workbook API (`workbook/worksheets`,
`usedRange`, `createSession`) as unsupported for application permissions (rechecked 2026-12-15).
A live tenant still answered all of them with HTTP 200 for an app-only token on 2026-12-15, for
`.xlsx` and `.xlsm` alike; a corrupt workbook answered 501 `unsupportedWorkbook` and a legacy `.xls`
403 `AccessDenied`. Downloading a file's content (`/content`) is documented for application
permissions. The same tables mark `GET /sites/{id}/drive`, the site's
default document library, as unsupported, yet a live tenant answered it with HTTP 200 for an
app-only token on 2026-12-14; the connector lists `GET /sites/{id}/drives` instead, so it depends
on neither answer.

Every other drive connector stores folders, files, spreadsheets and worksheets under the service.
SharePoint users find content by site first, then library, so the hierarchy keeps both levels.

The metadata sink sends create requests to the server in bulk, up to 100 per call, and the server
resolves the parent of every directory in a call before it stores any of them. On a live run with
the default batch size, every folder whose parent was in the same call failed with
`Entity not found: directory …`, and the files below it with it.

## Decision

- The site is the top Directory, of type `SharePointSite`. Its name is the site's Graph `name`,
  the last segment of its URL; the root site, whose `name` Graph returns empty, is named by its host
  name. Its display name is the site title. The directory filter never excludes it.
- Each document library is a Directory of type `SharePointLibrary` under the site, and each folder
  a Directory of type `Folder` under its library or folder. Paths are joined with `/`, as SharePoint
  shows them.
- An empty `driveId` ingests every document library returned by `GET /sites/{id}/drives`. A set
  `driveId` ingests that library only, and the test connection fails when the site has no library
  with that id.
- Worksheets and their columns come from downloading the `.xlsx`/`.xlsm` file and reading it with
  openpyxl in read-only mode: the header row plus at most 100 rows for type inference. The
  connector downloads workbooks up to 50 MB, by the `size` Graph reports before the download.
- `.xlsx`, `.xlsm` and legacy `.xls` files are Spreadsheets, as OpenMetadata's spreadsheet MIME
  types include `application/vnd.ms-excel`.
- A `.csv` or `.tsv` file is a File of type `CSV` whose columns come from its header row plus at
  most 100 rows. The connector downloads its first 1 MiB through a `Range` request; when the file
  is longer, the last, cut line is dropped before parsing. Bytes that are not UTF-8 are replaced
  rather than failing the file.
- Descriptions come from the site's and each library's Graph `description`, and for folders, files
  and workbooks from the library's Description column (`_ExtendedDescription`), read through
  `$expand=listItem` in the same children listing. SharePoint stores that column HTML-escaped, so it
  is unescaped; an empty value is no description.
- A file's `fileType` follows its extension (`pdf` is `PDF`, `docx` is `Document`, `tar.gz` is
  `Archive`, …); an unknown or missing extension is `Other`.
- A spreadsheet sits in its folder: its `parent` is the folder's Directory, looked up by fully
  qualified name for its id, and its name is the file name, which SharePoint keeps unique within a
  folder. Its fully qualified name is the folder's plus the file name, like a file's. Stale
  worksheets are reconciled across the whole service, against the same folder-based names.
- Files carry `checksum`, Graph's `quickXorHash`, and files and spreadsheets carry `fileVersion`,
  SharePoint's version label (`_UIVersionString`), read in the same `$expand` as the Description
  column. A worksheet's `worksheetId` is Excel's `sheetId` from the workbook, which stays with the
  sheet when it is renamed or moved.
- The metadata sink sends directories one at a time, as it already does containers, so a folder is
  stored before anything that names it as parent. This applies to every drive connector.
- `testConnections/drive/sharePoint.json` declares `GetSite`, `GetDrives` and `ListItems`. The one
  application permission the connector needs is `Sites.Read.All`.
- This OSS change merges before the Collate connector. `SharePoint` stays in
  `ServiceUtilClassBase.unSupportedServices` and in the visual-regression `excluded-connectors.json`
  fixture, because its source lives only in Collate.

## Consequences

A site with many libraries is ingested whole unless `driveId` or the directory filter narrows it.
Every fully qualified name carries the site level (`service.site.library.folder`), so the same
library name in two sites never collides. Spreadsheets sit in their folder like files and are
reached through the directory tree. Renaming a site's URL moves its whole tree to new names;
renaming its title does not. Each workbook is downloaded once per run, so the 50 MB cap bounds
both memory and transfer; each CSV/TSV costs at most 1 MiB. The
connector downloads workbooks even though the Excel workbook API answers app-only tokens, because
that answer is undocumented and can be withdrawn without notice. If Microsoft documents
application permissions for it, reading sheets through it would avoid the download, and this
record would be superseded. Moving the source to OpenMetadata would
mean removing `SharePoint` from `unSupportedServices` and the exclusion fixture, and superseding
this record.
