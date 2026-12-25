# IRIS Test Connection passes when a table or a view is visible

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** The connector's authors
- **Guard:** `test_iris_connection_checks.py`
- **Related:** [OpenMetadata #21743](https://github.com/open-metadata/OpenMetadata/issues/21743)

## Context

`GetTables` is a mandatory step of the IRIS connection test, and the metadata workflow runs the same steps when it
starts. The step asked for a visible table, so a Namespace, or a login, with views and no tables could not start a run,
although its views can be ingested. IRIS does not list an object the login holds no privilege on, so an empty list also
looks the same as a missing grant.

## Decision

`GetTables` passes when at least one schema that passes the filter lists a table or a view. It fails when none lists
either, and the message names both objects, the Namespace and the login's `SELECT`. The views of a schema are looked up
only when it lists no table. `GetViews` keeps its own check.

## Consequences

- A login that reads views only can test the connection and ingest them.
- A Namespace with neither a table nor a view still fails: that is the sign of a wrong Namespace or of a login without
  `SELECT`, and a pass would hide it.
- The step keeps the framework's name, `GetTables`, although a view is enough.
