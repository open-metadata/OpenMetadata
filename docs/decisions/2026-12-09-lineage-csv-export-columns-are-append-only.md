# Lineage CSV export columns are append-only

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `LineageRepositoryTest#testLineageCsvExports_KeepColumnOrder`
- **Related:** #40111 (adds `fromEntityDisplayName`, `toEntityDisplayName`)

## Context
`/lineage/exportAsync` and `/lineage/exportByEntityCountAsync` (Impact Analysis) return a CSV that
customers load into spreadsheets and scripts outside this repository. Some of those readers address
columns by position. Each export used to define its own copy of the header, so the two could drift.

## Decision
Both lineage CSV exports write one shared header, `LineageRepository.LINEAGE_CSV_HEADERS`. A new
column is appended after the existing ones. Existing columns are never reordered, renamed or
removed. Backports keep the same order as `main`.

## Consequences
Positional readers keep working across releases. A related value is not placed next to the column it
describes (for example, display names sit at the end rather than beside the FQNs). Reordering or
removing a column needs a new record and a release note, since it breaks consumers.
