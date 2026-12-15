# CSV previews cap at 500 rows and the text preview's character limit

- **Status:** Accepted
- **Revisions:** v1 2026-12-15 (initial)
- **Deciders:** UI team
- **Guard:** `FilePreviewer.utils.test.ts` › `parseCsvPreview`; `CsvRenderer.test.tsx` › caps rows
- **Related:** #40704

## Context
Context Center previews CSV documents as a table (`common/FilePreviewer/CsvRenderer.tsx`). The file
can be up to the 25 MB preview limit, and the table is a plain core `Table`, not virtualized. Without
a cap a single file could put hundreds of thousands of cells, or one multi-megabyte cell, into the
DOM. The plain-text preview it replaced was already capped at `MAX_PREVIEW_TEXT_CHARS` (100,000).

## Decision
`parseCsvPreview` parses at most `MAX_PREVIEW_TEXT_CHARS` characters and shows at most
`MAX_PREVIEW_CSV_ROWS` (500) data rows under the header row. When the character cut lands inside a
row, that partial row is dropped rather than shown cut off. The existing "Preview truncated"
notice appears whenever either cap applies; the full file stays available through Download.

## Consequences
The preview stays fast for any file the modal accepts, and reads as a sample, not the whole file.
500 rows is a judgment call: enough to judge a file's shape, small enough to render without
virtualization. Raising it substantially, or previewing whole files, needs a virtualized grid first.
