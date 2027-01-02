# Odoo is ingested over XML-RPC as one table per model, with foreign keys applied after all tables exist

- **Status:** Accepted
- **Revisions:** v1 2026-12-29 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `TestTables` and `TestForeignKeys` in `ingestion/tests/unit/source/database/odoo/test_metadata.py`; `NestedSecretConverterCoverageTest` for the connection's secrets
- **Related:** issue #26102, PR #41898

## Context

Odoo is an ERP whose schema lives in its own metadata models (`ir.model`, `ir.model.fields`), not
only in the PostgreSQL tables behind it. A connector had to pick an access path, a shape for the
entities, an ordering for foreign keys, and paging and timeout values for a remote API.

## Decision

- **Access path.** Odoo is ingested as a `database` service only through its XML-RPC API
  (`/xmlrpc/2/common` to authenticate, `/xmlrpc/2/object` `execute_kw` with `search_read`).
  Direct SQLAlchemy/PostgreSQL access was considered and rejected: it needs database credentials,
  and it exposes technical tables rather than Odoo's own model and field definitions.
- **Connection contract.** The `Odoo` enum value in `databaseService.json` and the
  `odooConnection.json` fields `hostPort`, `odooDatabase`, `username`, `password`, `verifySSL`
  (default `no-ssl`) and `sslConfig` are read by the server, the UI and ingestion. `odooDatabase` is
  both the Odoo database to log in to and the OpenMetadata database name.
- **Entity shape.** Every non-transient model that has an `id` field becomes a table, named by its
  technical model name (for example `res.partner`), under one schema called `odoo`. `id` is the
  primary key.
- **Foreign keys are applied last.** `many2one` fields are queued while tables are created and are
  applied in `yield_table_constraints`, as one patch per table, after every table exists. The backend
  rejects a foreign key whose referred table does not exist yet. A foreign key to a model that was not
  ingested is skipped.
- **The model listing is read in full before any table is yielded.** A listing that fails part-way
  yields no tables. Streaming it would let `markDeletedTables` soft-delete every table the failed
  listing never reached.
- **Paging and timeout.** `ir.model` and `ir.model.fields` are read with `search_read` in pages of
  500 rows (`PAGE_SIZE`), with a 60 second timeout on each XML-RPC call (`REQUEST_TIMEOUT_SECONDS`).
  Both are judgment calls, not measured limits: pages bound the size of one response, and the
  timeout keeps a stalled Odoo server from hanging a run indefinitely.

## Consequences

- Only metadata extraction is offered, because the connection declares only
  `supportsMetadataExtraction`.
- Later changes must not emit foreign keys inline with table creation or stream the model listing.
- Revisit the page size and timeout if a real instance shows timeouts or very slow listings.
