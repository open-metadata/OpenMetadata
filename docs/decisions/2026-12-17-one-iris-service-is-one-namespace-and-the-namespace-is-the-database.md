# One IRIS service is one Namespace, and the Namespace is the database

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial); v2 2026-12-23 (the `USER` default is recorded)
- **Deciders:** The connector's authors
- **Guard:** `test_iris.py` (`test_database_is_the_namespace_verbatim`, `test_url_carries_the_namespace_and_no_schema`,
  `test_namespace_keeps_case_and_percent`)
- **Related:** [OpenMetadata #21743](https://github.com/open-metadata/OpenMetadata/issues/21743)

## Context

IRIS has no database level inside an instance: a connection opens one Namespace, and the SQL schemas live in it. The
OpenMetadata hierarchy is service, database, schema, table, and the names form every fully qualified name (FQN).

## Decision

One service connects to exactly one Namespace, through the required `namespace` connection field. The Database name is
that Namespace, verbatim and with the case IRIS stores. Each SQL schema is a Database Schema, so an FQN is
`<service>.<Namespace>.<schema>.<table>`. `get_database_names` yields the Namespace, and the SQLAlchemy URL carries it
as its database part. The connection has no `databaseName` or `databaseSchema` field.

## Consequences

- The Namespace is part of every FQN: renaming it, or pointing the service at another one, creates new entities.
- Cataloging two Namespaces takes two services.
- A multi-Namespace service would be a new record that follows OpenMetadata's multi-database pattern.
- dbt artifacts for IRIS must carry `database = <Namespace>` and `schema = <schema>` to match.

## Amendment (v2, 2026-12-23)

`namespace` is required, and `irisConnection.json` gives it the default `USER`, a Namespace that an IRIS installation creates.
The default only prefills the form: a user whose data is in another Namespace replaces it, and the service still
connects to exactly one.
