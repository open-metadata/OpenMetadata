# An IRIS profile query wins over a percentage sample

- **Status:** Accepted
- **Revisions:** v1 2026-12-19 (initial)
- **Deciders:** The connector's authors
- **Guard:** `test_iris_sampler.py` (the profile-query tests)
- **Related:** [OpenMetadata #21743](https://github.com/open-metadata/OpenMetadata/issues/21743)

## Context

IRIS SQL has no random function, so the IRIS sampler skips a table whose sample is a percentage below 100. A table can
also carry a profile query that supplies the rows to profile, and the percentage can be inherited from the schema, the
database or the pipeline.

## Decision

The IRIS sampler neither applies nor rejects a percentage sample when a profile query supplies the rows, because the base
sampler reads the rows from the query and never applies the percentage. Without a profile query (absent or empty), a
percentage below 100 still skips the table with one warning per run.

## Consequences

- A table with a profile query is profiled whatever percentage it inherits, and no warning is recorded for it.
- The percentage rule keeps its meaning for every table that is sampled from the table itself.
- A change to how the base sampler treats a query with a percentage makes this record stale and needs a new revision.
