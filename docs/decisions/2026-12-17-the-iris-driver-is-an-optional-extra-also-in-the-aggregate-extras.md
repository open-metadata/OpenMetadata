# The IRIS driver is an optional extra, also present in the aggregate extras

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial)
- **Deciders:** The connector's authors
- **Guard:** `reviewer`, and the driver check of the connector's build (it lists the extras that install the driver)
- **Related:** [OpenMetadata #21743](https://github.com/open-metadata/OpenMetadata/issues/21743)

## Context

The InterSystems IRIS connector needs InterSystems' official driver (`intersystems-irispython`) and SQLAlchemy dialect
(`sqlalchemy-intersystems-iris`). Both are published under InterSystems' own terms, which are not an open-source
licence. `setup.py` builds `all`, `all-dev-env` and `slim` from every plugin that is not on their exclusion lists, as it
does for `hdbcli` and `teradatasql`, which are also under their vendors' terms.

## Decision

The two packages enter only through the `iris` plugin entry of `ingestion/setup.py`, pinned. They are never a core
dependency and never vendored. They are installed by these extras: `iris`, `all`, `all-dev-env` and `slim`. The last
three get them because `iris` is not on their exclusion lists; OpenMetadata's own test environments install `all`, so
the connector's tests run in CI.

## Consequences

- A user who installs `openmetadata-ingestion` without an extra gets no InterSystems package.
- `slim` ships in images, so a non-open-source driver is there on purpose. Putting `iris` on an exclusion list, as
  `db2` is, or removing it from an aggregate needs a new record; the connector then stops with a message that names the
  missing extra.
- A change of the pins is a change of a third party's terms and is reviewed as such.
