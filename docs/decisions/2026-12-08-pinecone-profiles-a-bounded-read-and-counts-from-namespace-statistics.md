# Pinecone profiles a bounded read of each namespace, and counts the namespace from Pinecone's statistics

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial)
- **Deciders:** Aydin Geeringh
- **Guard:** `ingestion/tests/unit/topology/database/test_pinecone.py` (`TestSampler`, `TestProfiler`,
  `TestDataQuality`, `test_every_call_times_out_and_throttled_reads_are_retried`)
- **Related:** #40072

## Context

Pinecone charges read units for every record read, and a serverless namespace can hold millions of
records. Reading records is slow too: a serverless index lists 100 IDs per call and fetches 50
records per call, and a pod index can only be sampled with a similarity query of at most 1,000
results. Yet a namespace's table should still report the namespace's real size, not the size of
what was read.

## Decision

- Schema inference reads `sampleSize` records (default 100, at most 1,000). Lineage reads
  `lineageRecordLimit` records (default 1,000, at most 100,000) in the same read.
- Profiling and data quality read the table's profile sample, static or dynamic: 10,000 records
  when none is set, never more than 100,000. A percentage applies to the namespace's record count.
- A pod index is sampled with one top-K query, so every read of it stops at 1,000 records,
  whatever the settings ask for.
- Sample data and auto-classification read `sampleDataCount` records (default 50).
- Row count and size come from Pinecone's namespace statistics, not from the read, and so do the
  `tableRowCountToBeBetween` and `tableRowCountToEqual` data quality tests, whose results say they
  measured the whole namespace. A table with a partition or a sample query set counts the records
  that keeps instead, from the read, in its profile and its row-count tests alike, since the
  namespace's count is not theirs. A size of 0 for a
  namespace holding records is left blank: Pinecone has been seen reporting it. Column count is
  the table's catalog columns, vector included.
- Vector values are never read, so the vector column is empty in every read. The profiler leaves
  it out, and a column data quality test on it is aborted, saying so, rather than run over the
  empty column.
- The read actually made is reported as the sample, in rows, whenever it is smaller than the
  namespace (`_resolve_sample_config`, `applies_sampling`), so table profiles and data quality
  results say what they were measured on.
- Only numeric columns are type-cast, to floats as Pinecone stores them. Casting a column with
  missing values to `str` or `bool` turns the gaps into `"nan"` or `True`, and Pinecone records
  often omit fields.
- Every Pinecone call is a read, so GETs and POSTs alike are retried up to 3 times with
  exponential backoff (factor 1) on 429, 500, 502, 503 and 504, and each attempt times out after
  30 seconds. A throttled read can therefore cost up to four times its read units.

## Consequences

Read-unit spend follows the configuration, not the namespace's size. Column metrics and data
quality verdicts on a larger namespace describe the records read, and say so; row-count tests are
exact, since the count costs no read, unless a partition or sample query narrows the table. Raise the defaults only after measuring the read units a
larger read costs.
