# Stored-procedure query history is spooled to disk in 1000-row fetches before any row is processed

- **Status:** Accepted
- **Revisions:** v1 2026-12-01 (initial)
- **Deciders:** ulixius9
- **Guard:** `TestStoredProcedureHistoryIsSpooled` in
  `ingestion/tests/unit/ingestion/lineage/test_stored_procedure_lineage.py`
- **Related:** #38995, #38997

## Context
`StoredProcedureLineageMixin` read each history statement with `.all()`. On Snowflake that history
holds every statement run inside a `CALL` across the account for `queryLogDuration`, with the full
statement and procedure text on each row, so a busy account OOM-killed the ingestion pod before any
lineage was written. Handing the open cursor straight to lineage processing would bound memory, but
it would let parsing pace the fetch, and Snowflake downloads result chunks lazily from presigned URLs
that expire after 6 hours, so a long run would lose the tail of its history.

## Decision
- Each history statement is fetched with `Result.yield_per(STORED_PROCEDURE_FETCH_SIZE)`, 1000 rows,
  and written to a temporary file **before the first row is yielded**. Lineage then reads the file
  one row at a time. Memory is then bounded by 1000 rows rather than the whole history; 1000 is
  the batch the access-history lineage path already fetches in production, and keeps driver round
  trips few. Lower it before raising it: a row carries its procedure body until it is spooled.
- `Result.yield_per`, not the `yield_per` / `stream_results` execution option: that option asks for
  a server-side cursor, which psycopg2 (Redshift) refuses under the `AUTOCOMMIT` engines `builders.py`
  creates, and which `mssql+pytds` answers with zero rows.
- Rows are written as validated `QueryByProcedure` JSON lines, not pickled driver values (pytds
  `datetimeoffset` values carry a tzinfo that cannot be unpickled), and without `procedure_text`,
  which only feeds the procedure-name fallback that has already run by then.
- A fetch that fails or is interrupted closes its file and yields nothing, so the narrowing and
  failure path sees the same all-or-nothing statement it did with `.all()`.

## Consequences
Peak memory is one fetch batch instead of the whole history, and the time to the first row is
unchanged, since `.all()` also finished the fetch first. The stage holds temporary disk roughly the
size of the history (minus procedure bodies) for its length; its size is logged per statement. The
psycopg2 driver still buffers the raw result in libpq, so Redshift gains less; streaming it fully
needs a server-side cursor that works under `AUTOCOMMIT` (`WITH HOLD`). Revisit if a source needs
rows before its history fetch completes, or if temp disk on the ingestion pod becomes the limit.
