# The IRIS warning dedup sets are capped at 1000 keys

- **Status:** Accepted
- **Revisions:** v1 2026-12-19 (initial); v2 2026-12-23 (the sampler's keys and the unknown types are capped too)
- **Deciders:** The connector's authors
- **Guard:** `test_iris_access.py`, `test_iris_vector.py`, `test_iris_sampler.py` and `test_iris_types.py` (the tests that
  set `REPORT_CAP` low)
- **Related:** [OpenMetadata #21743](https://github.com/open-metadata/OpenMetadata/issues/21743)

## Context

The connector records one warning per problem object per run (a table or a column the login cannot read, a VECTOR column
whose parameters cannot be parsed) and keeps the keys it has already reported in a set on the source. A catalog with many
such objects would grow the sets without a bound, and the project's rules ask that every cache be bounded.

## Decision

`first_report` remembers at most `REPORT_CAP` (1000) keys. Past the cap a new key is still reported but not remembered, so
a repeat of it may be reported again; a warning is never dropped.

## Consequences

- 1000 is the top of the 100 to 1000 range the project's rules give for a cache cap. Each key is one problem object of
  one run, and a run with more than 1000 distinct problem objects is dominated by its warnings anyway. A key is a small
  tuple or string, so a set is on the order of 100 KB at the cap.
- Past the cap a repeat can appear twice in the run's warnings: a few extra lines, not a lost one. Dropping the new keys
  instead would hide problems, which the warnings exist to show.
- The VECTOR column map is not capped; its record says why.

## Amendment (v2, 2026-12-23)

Two more records follow the cap: the keys `report_once` keeps for each client in the sampler and the test-suite
interface, and the unmapped types in `UnknownTypes`. The weak reference to the client frees the sampler's keys only when
the client dies, at the end of the run, so it did not bound them within one. `REPORT_CAP` and `first_report` moved to
`iris/dedup.py`, which every module of the package can import.
