# Connection attempts use detached settings

- **Status:** Accepted
- **Revisions:** v1 2026-11-24 (initial)
- **Deciders:** COL-8894 implementation
- **Guard:** ingestion/tests/unit/test_connection_settings_isolation.py; reviewer
- **Related:** https://github.com/open-metadata/openmetadata-collate/issues/8894

## Context

Building a client can add tokens, driver arguments and temporary certificate paths. Reusing those
values as configured settings contaminates retries, database discovery and later workflows.
Downstream distributions also call shared builders directly.

## Decision

`copy_connection_settings` in `metadata.ingestion.connections.secrets` copies Pydantic storage and
ordinary containers with shared references preserved. Opaque sessions, authentication objects and
other live resources retain identity; copying never calls their deepcopy hooks or serializes them.
`resolve_connection_values` resolves driver option secrets in a detached copy at the build boundary.

`IsolatedConnection` is an opt-in lifecycle owner. It snapshots constructor settings, exposes a
defensive read-only view and supplies a fresh copy to `_get_client_from_settings` on each build.
Changing configured settings constructs another owner. The existing `BaseConnection` keeps its
writable settings contract. Client caching, borrowing, failure teardown and close/reopen remain
owned by the base lifecycle.

SQL preparation, SSL preparation and legacy registry dispatch also detach their inputs. Sources
continue owning upstream TLS managers and explicitly pass prepared settings to clients. Those
managers outlive their dependent clients. Database and retry-host choices are explicit copies;
resolved tokens and certificate paths do not become durable workflow configuration. Matillion's
Collate ETL client owns a manager only when it creates one; externally prepared paths stay borrowed.

## Consequences

Migrated owners and protected boundaries keep caller settings reusable after success or failure.
Opaque objects are borrowed, so copying does not acquire their cleanup responsibility. Unmigrated
owners and other direct module builders remain a staged migration; this is not a universal purity
guarantee. The legacy helper returning a bare client retains its existing successful-close TLS
ownership limitation.
