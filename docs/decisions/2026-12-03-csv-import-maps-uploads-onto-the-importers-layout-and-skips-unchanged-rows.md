# A CSV import maps the upload onto the importer's layout and skips unchanged rows

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial, through an embedded DuckDB) · v2 2026-12-04 (the import page's job poll) · v3 2026-12-07 (plain Java on the server and papaparse in the browser replace DuckDB)
- **Deciders:** Aydin Geeringh
- **Guard:** `CsvImportPlannerTest`, `CsvRowsTest`, `CsvImportExportConfigurationTest#theDefaultLimitLeavesHeapForEveryImportTheWorkerPoolRunsAtOnce`, `CsvDelimiterTest`, `CsvHeaderMatcherTest`, `EntityCsvTest#test_aRowThatThrowsFailsAloneAndTheImportContinues`, `CsvImportFlexibleFilesIT`, `TestCaseCsvDomainIsolationIT#test_importCsv_explicitDenyOnTestCaseRefusesRowAllowedOnTable`; UI `CsvUpload.utils.test.ts`, `BulkEntityImportPage.utils.test.ts` (the job poll)
- **Related:** ADR:2026-11-20-a-method-returns-once

## Context

A customer import of a database service export (79,000 rows, 8 MB, edited in Excel) took over an
hour of wall time and failed three ways before it ran:

- The file was saved semicolon-separated, so the header was one field and the import aborted.
- Excel added a `Column1..N` row above the header and the headers were retitled ("Entity Type",
  "FQN"), so the exact header check failed.
- Columns the user did not edit (`column.dataType`) were left out, and one row's exception aborted
  the whole job.

Every row then ran the per-row pipeline three times (preview, validate, import), although about
85% of the rows were unchanged. The upload was carried in the job row, which capped imports at
20 MB / 100,000 rows; the UI advertised 10 MB.

## Decision

1. **The upload is read in Java** (`CsvRows`), every value as text, in file order. The delimiter is
   chosen by `CsvDelimiter` (a comma-first sniffer reads a narrow `FQN;Description` file as one
   column). Values are read as RFC 4180 and Commons CSV read them (a quote opens a quoted value only
   as its first character; inside one a doubled quote is a quote and a line break is text). Text
   after a closing quote stays in its value. A quote that is never closed refuses the file, naming
   its record: read on, it would make every later row part of one value, written to one entity,
   with the rest of the file silently gone. A byte-order mark is dropped and empty lines are
   skipped. Each record keeps its own length (a value past its end reads as empty), so one wide
   record costs only its own values, and a record of more than 4,096 values (`CsvRows.MAX_COLUMNS`)
   refuses the file as soon as it is read: a file of separators cannot exhaust the heap. The browser
   sends a file it cannot read this way (a quote error, a record past the cap) as decoded, for the
   server to read: it keeps text after a closing quote, and refuses an unclosed quote or a record
   past the cap with its reason.
2. **The importer's own export is the header template.** Headers are matched by name
   (`CsvHeaderMatcher`: letters and digits only, a few aliases such as `FQN`, singular/plural), in
   any order, below a junk first row. An optional prefixed header may come without its prefix
   (`Description` for `column.description`); a required one must be named in full, so another
   layout's file (a schema export's `name` on a table page) is still rejected. A column whose header
   matches none of the layout's is not imported, nor is one under a blank header, and an import
   job's message (and, before upload, the page) names it. A file is refused, before anything is
   written, when its header is exactly another documented layout's (`CsvLayouts`) and not the
   import's own, or another layout claims more of its columns than the import's does (a tie is the
   import's, as partial files share few columns): a schema's recursive export on a schema imported
   without recursion, a database service's export imported into a database, or a metric file on a
   glossary, would otherwise write its rows as the wrong kind. A database and a schema share one
   header, and import each other's files as before. So is a file without the column that identifies
   its rows. The export is used, not the documentation type, because an importer validates the
   layout its export writes (a table import is "recursive" in the UI but takes the table layout).
   With no export, the upload is only re-delimited, never re-mapped. The export is read only for an
   importer who passes the export endpoint's own check (`authorizeCsv` with `VIEW_ALL`; for users,
   access to the emails it carries,
   ADR:2026-10-30-a-users-csv-export-needs-access-to-the-emails-it-carries): an import fills absent
   columns from it and echoes them in its result. Anyone else's upload is imported as written, as
   before: exact headers, nothing filled, no row skipped. An asynchronous import records that check
   when it is queued.
3. **Rows join the export on the key their importer declares**
   (`EntityRepository.getCsvKeyHeaders`): entityType + fullyQualifiedName for a hierarchy's
   recursive CSV, parent + name for glossary terms, entityFQN + name for test cases, name where it
   is unique. A qualifier may be left out of the file; the identifier may not. An importer that
   declares no key, or whose layout lacks one of its headers, is not compared at all: its rows go
   through the pipeline as written. Identical export rows are one entry (a user is listed once per
   team). A row whose key the export holds more than once fails, naming the key column that would
   choose between the entries ("add the parent column"): it is neither merged with a guessed entry
   nor sent on with its absent columns empty. A column absent from the file keeps the stored value;
   a present, empty cell still clears it. An export writes an entity's own owners, reviewers and
   retention period, not those it inherits, which written back would become its own; and a user's
   teams within the importing hierarchy, which an import keeps outside it. A hierarchy row whose
   name is not the last part of its fullyQualifiedName fails: the import matches it on the one and
   the importer finds it by the other. A row the export does not hold gets the absent columns empty,
   so it may only create: when its importer finds an existing entity for it anyway (a glossary term
   moved to another parent, a user outside the importing team, a name differing only in case, a
   column of another schema's table, an asset the importer's export left out), the row fails and
   names the columns the file lacks (`EntityCsv.rejectBlankedUpdate`), once the row is authorized
   and naming what the row names, not the entity found. A row equal to the stored one is skipped and
   reported as `Entity unchanged`; the pipeline sees only changed and new rows, and the merged
   result keeps one row per uploaded row, in file order. A row type that writes only part of its
   layout declares those headers (`EntityRepository.getCsvUpdatableHeadersByRowType`): a column row
   of the database hierarchy, whose owner, tier and domain cells an Explore export fills with its
   table's values, and a nested service-asset row are compared on the cells they write. Rows are
   skipped only for an admin importer: a skipped row is never authorized, and for anyone else
   "unchanged" against "refused" would tell them which guesses match the catalog. Only a skipped row
   is reported unchanged; any other row reports what the pipeline did with it. An import in which no
   more than one row changes records no bulk-import version. A row with more values than the file's
   header has columns (a separator inside an unquoted value) fails, rather than importing with its
   last value cut short. A file whose header matches no layout goes to the pipeline with such values
   kept, for its header check to fail.
4. **A row that throws fails alone** (`EntityCsv.processRecord`); cancellation and a lost database
   connection still stop the job, after the search documents and change events of what it wrote are
   flushed. An importer that takes several rows in one call (the table import, which writes its
   columns as one patch) checks each row before applying it and fails its own rows; what still
   escapes such a call fails the import, since it cannot be pinned on a row. Every patch an import
   writes (a table's columns, a service asset) records the change event a REST edit records, unless
   it is held for approval; a service asset's dry run previews that patch. A batched update records
   the owners, domains and tags it adds and removes, so search refreshes what children inherit even
   when their own rows are skipped as unchanged. A team's edges to its child teams are kept: a team
   file has no children column. When the rows applied to a table together leave it invalid, each of
   them fails. In a database or schema file, an existing column whose `column.dataType` cell is
   empty keeps its type; a table file requires that cell, so such a row fails alone, as does a row
   that adds a column from a table file without that header. An ARRAY column's empty
   `column.arrayDataType` keeps its stored element type, and an ARRAY column a file adds must name
   one. An existing column keeps its position: a row's place in a partial file says nothing about
   it. A column the file adds goes after its siblings.
5. **Uploads and large import results live in `background_job_payload`**, gzip+base64 in 4 MB
   slices keyed by a payload id written before its job, so no statement nears MySQL's
   `max_allowed_packet` and any server can run the job. The size limit is
   `csvImportExport.maxImportBytes`; the entity import has no row cap (the column search import
   keeps its own 100,000-row cap). The planner streams the upload and the export: it holds an index
   of the export's rows and each upload row as the CSV line the pipeline is given, never a whole
   file as separate strings. Measured as the smallest heap that completes the in-memory chain
   (plan, the pipeline's parsed rows and results, merge) for database service exports of 8 and 33
   MB, an import needs about 5 bytes of heap per byte of an unchanged file and about 16 when every
   row changes; main's pipeline alone needs about 14.5 for the same file. That figure is per byte
   of the rows the plan builds: a file that leaves columns out is filled from the catalog to the
   export's width (a three-column file of a database service needs about 24 per uploaded byte), so
   the planned rows may come to the limit and an eighth (re-encoding a full file changes its size
   by a few percent), and a file filled past that is refused. Up to three import jobs run at once
   (and the synchronous import endpoints are not gated), so unless set the limit is 1/96 of the
   heap, at most 1 GB: about 10.7 MB at the default 1 GB heap, where three imports that change every
   row need a little over half of it. That is above main's effective cap for a database service
   file (100,000 rows, about 9 MB), but below its 20 MB for files of wider rows: such a file needs
   the limit raised with the heap. The target's export is held besides, in full, as text and then
   as an index of its rows; it grows with the catalog, and the limit does not bound it. An operator
   who raises the limit sizes the heap to match.
6. **The browser does the same reading first** (papaparse, with the server's delimiter choice and
   column cap): it decodes Windows-1252 when the bytes are not UTF-8, re-delimits, drops the junk
   and blank rows, renames recognisable headers, and lists per-row problems before upload. It never
   reorders or drops columns; the server owns the layout.
7. **Every service type has a CSV.** Services without a hierarchy of their own (dashboard, pipeline,
   messaging, ML model, storage, search, API, LLM, MCP) share one layout (`serviceAssets`): an asset
   row, then its nested columns, fields, tasks or features, keyed by entityType and
   fullyQualifiedName. These imports update existing assets only; ingestion owns their structure.

## Consequences

- An export edited in a few places and imported back by an admin costs the per-row pipeline only
  for the edits; a non-admin's import still runs every row through it. Anyone may upload just the
  key and the columns they changed.
- Skipped rows can no longer repair what another row's write damages, so a write must not drop
  what its row does not carry: a table row is written with its columns (and their tags) loaded.
- Each import (and each preview) runs one export of its target; that is the price of the diff, and
  it is much cheaper than running every row through the pipeline.
- Nothing is packaged for it: the reading and the comparison are plain Java over the upload and the
  export, and the browser reads with papaparse, already a dependency.
- Revisit if the export of a target becomes slower than the import it saves, or if an importer's
  export stops writing the layout it validates.

## Amendment (v2, 2026-12-04): the import page's job poll

The import page **polls its job every 10 s** (`IMPORT_JOB_POLL_INTERVAL_MS`, in
`BulkEntityImportPage.utils.ts`) while the job runs, for a page whose websocket dropped (a server
restart, a proxy timeout). A poll reports progress only while the socket is down, and a job's end is
handled once, from whichever channel reports it first. The interval is 10 s because each status
read carries the job's whole log, a line per batch. A dropped socket therefore delays seeing the end
by at most 10 s.

## Amendment (v3, 2026-12-07): no DuckDB

v1 read uploads and compared them with the export in an embedded DuckDB, on the server (JDBC) and
in the browser (WebAssembly). Review asked not to package another database. Timing showed the
speed came from what the plan does, not from DuckDB, so the same plan now runs in Java and the
browser reads with papaparse. v2's DuckDB-wasm timeouts, and the `application/wasm` content type
the server needed for them, went with it.

Measured on a local Postgres with a database service shaped like the customer's export (78,005
rows: 1 database, 4 schemas, 2,100 tables of 36 columns, 300 stored procedures), through
`importAsync`, before this change:

| | `main` | v1 (DuckDB) |
| --- | ---: | ---: |
| Full file, 12,000 column rows edited: dry run | 66 s | 10 s |
| Full file, 12,000 column rows edited: import | 287 s | 40 s |
| Only the 12,000 changed rows: import | 61 s | 60 s |
| The export imported back unchanged: import | 271 s | 10 s |

Given only the changed rows, `main` drops to 61 s and DuckDB is no faster; the gain is skipping
unchanged rows, which needs no database.
