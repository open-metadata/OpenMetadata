# A Pinecone namespace that cannot be listed or read keeps its table, and an unlisted index fails the run

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial)
- **Deciders:** Aydin Geeringh
- **Guard:** `ingestion/tests/unit/topology/database/test_pinecone.py`
  (`test_an_index_whose_namespaces_cannot_be_listed_is_left_out_of_table_deletion`,
  `test_a_namespace_whose_records_cannot_be_read_keeps_its_table`,
  `test_a_run_that_could_not_list_an_index_fails`)
- **Related:** #40072, ADR:2026-10-30-an-empty-seen-set-deletes-the-scope-only-when-the-connector-confirms-its-listing

## Context

`markDeletedTables` soft-deletes the tables of each schema that the run did not report.
`delete_entity_from_source` sends the run's whole seen set with a per-schema scope, so the server's
guard against an empty seen set does not cover one index failing while others list. Pinecone calls
fail for reasons unrelated to the data: throttling, server errors after retries, a project that only
accepts traffic through private endpoints. `CommonNoSQLSource` only logs a failed table listing, and
a failed record read never registers the table.

## Decision

- When listing an index's namespaces fails, the source reports a failure for the index and leaves
  the index out of the end-of-run table deletion, rather than vouching for its tables one by one
  (which would need another listing that can fail too). Once the run is done, it fails with
  `WorkflowFatalError` whatever the success threshold: one failure among many tables would
  otherwise pass, and the index's tables would stay frozen under a green pipeline.
- When reading a namespace's records fails, the table is added to the seen set as if it had been
  ingested, alongside the failure the base source reports.

## Consequences

A transient failure leaves tables, with their profiles, tests and lineage, in place, and the run
reports the failure; a failed listing fails the run. A namespace deleted in Pinecone between the
listing and the read keeps its table until the next run that lists without it.
