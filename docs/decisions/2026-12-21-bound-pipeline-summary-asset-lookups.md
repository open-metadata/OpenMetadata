# Pipeline summaries load observed tables in bounded batches

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** TeddyCr
- **Guard:** PipelineImpactLoaderTest, PipelineResourceIT, reviewer
- **Related:** [Issue #41097](https://github.com/open-metadata/OpenMetadata/issues/41097), [PR #41205](https://github.com/open-metadata/OpenMetadata/pull/41205)

## Context

Each pipeline summary used to query the extension table separately. A prefix lookup could scan
the table repeatedly and include observations for pipelines with longer names. A single pipeline
can observe thousands of tables, so limiting the number of input pipelines alone leaves the
intermediate result size unbounded.

## Decision

Match the full stored extension key, including case. Read up to 100 pipeline keys per query.
This covers a 100-row summary page in one group and bounds the size of a group that might need
to be retried. Read at most 1,000 extension and table ID pairs per page, ordered by extension
and ID. This allows ten tables per pipeline on average in a full group before another read,
and bounds the distinct table IDs passed to each bulk lookup. Resume after the last pair so
one pipeline can span pages.

## Consequences

Keep every resolved table name in the response. Only intermediate reads are bounded.
If a row cannot be decoded, discard the partial results and split the group to isolate the
affected pipeline. A connection or SQL execution failure keeps the empty fallback for that
group without multiplying failed queries. Revisit the limits if measured query counts or
memory use under concurrent requests justify a change.
