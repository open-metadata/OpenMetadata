# The IRIS VECTOR column map is published once, complete, and never capped

- **Status:** Accepted
- **Revisions:** v1 2026-12-19 (initial)
- **Deciders:** The connector's authors
- **Guard:** `test_iris_vector.py` (`test_a_second_worker_waits_for_the_dictionary_read_and_gets_the_rows`,
  `test_no_cache_is_visible_while_the_read_is_in_progress`,
  `test_a_failing_read_under_two_workers_gives_one_attempt_and_one_hint`)
- **Related:** [OpenMetadata #21743](https://github.com/open-metadata/OpenMetadata/issues/21743)

## Context

IRIS reports a VECTOR column as `varchar` in the SQL catalog, so the connector reads the class dictionary once per run to
find which columns are VECTORs. With more than one worker, a worker that arrived during that read could see a cache that
was still empty and catalog a VECTOR column as VARCHAR.

## Decision

`_vector_columns` assigns `_vector_cache` only after the dictionary read has finished, under a per-source lock, so every
worker sees no cache or the complete one. Workers that ask during the read wait for it. A read that fails is attempted
once and warned once per run (`IRIS-VECTOR-GRANT`), and it publishes an empty, complete map. The map has no size cap.

## Consequences

- The map holds one entry per VECTOR column in the Namespace, filled once and never grown afterwards. A cap would drop
  entries and catalog a VECTOR column as VARCHAR, the defect this record prevents, so it is the one structure here that
  is left unbounded on purpose. The per-run warning sets are capped instead.
- Reading the dictionary per schema, to bound it, would give up the one-read-per-run rule and the tests that state it.
