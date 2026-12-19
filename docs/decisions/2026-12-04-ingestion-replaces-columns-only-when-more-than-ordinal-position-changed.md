# Ingestion replaces a column array only when more than ordinalPosition changed

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** Ingestion maintainers
- **Guard:** `TestBuildPatchColumnPositions` in `ingestion/tests/unit/metadata/ingestion/models/test_patch_request.py`, and reviewer for the server/UI sort
- **Related:** #39787, PR #39801, #18246, #15563, ADR:2026-11-24-column-deep-link-page-mirrors-server-column-sort

## Context
`build_patch` renumbers `ordinalPosition` 1..n on array entity fields (#18246, #15563) and, when the
array then differs from the stored one, sends a full `replace /columns` (or `/fields`) built from
the patch's original snapshot. On tables whose stored positions are missing or gapped, every patch
differed, so an unrelated patch (e.g. the dbt owner patch) overwrote column descriptions written
after its snapshot was read.

## Decision
`build_patch` compares the arrays with `ordinalPosition` stripped and sends the replace only when
other column content differs. Stored positions may stay missing or gapped until the next real
column change, which renumbers them 1..n.

This relies on every reader ordering columns by `ordinalPosition` with missing values last, using a
stable sort over the stored array order: `TableRepository.columnComparator` and
`ChildFieldPageReader.sortChildFields` on the server, `getColumnPageForFqn` in the UI.

## Consequences
Unrelated patches no longer clobber concurrent column writes, and no longer backfill positions. If
a reader ever sorts missing positions first or uses an unstable sort, columns of tables that were
never renumbered appear out of order; changing that sort means revisiting this record.
