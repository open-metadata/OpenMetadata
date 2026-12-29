# IRIS access gaps and unsupported features are warnings, never failures

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial); v2 2026-12-18 (a custom profile query is exempt from the percentage skip);
  v3 2026-12-19 (query-log lineage without a log file is one warning, `IRIS-LINEAGE-UNSUPPORTED`);
  v4 2026-12-19 (the profiler step records a skipped table as a warning, not as a failure);
  v5 2026-12-23 (so does the data-quality step)
- **Deciders:** The connector's authors
- **Guard:** `test_iris_access_guard.py` (no silent handler in the package), `test_iris.py`, `test_iris_sampler.py`,
  `test_iris_types.py`, `test_iris_vector.py`; `Test003QueryLineage` in `test_iris.py` guards the v3 amendment, the
  sampler tests for the profile query guard v2, `test_iris_profiler_skip.py` guards v4, and
  `test_iris_dq_skip.py` guards v5
- **Related:** [OpenMetadata #21743](https://github.com/open-metadata/OpenMetadata/issues/21743)

## Context

A login with `SELECT` on a schema can list more objects than it can read, and IRIS does not support some things the
profiler asks for (a random function, percentile functions). The framework's default for such an error ranges from
failing the run to a debug log line that nobody sees.

## Decision

What the login cannot read, and what IRIS does not support, is recorded as a warning in the ingestion status with a
fixed prefix, once per kind per run (per object and feature for access), and the run goes on. The prefixes are
`IRIS-ACCESS`, `IRIS-UNKNOWN-TYPE`, `IRIS-VECTOR-GRANT`, `IRIS-VECTOR-PARAMS`, `IRIS-PROFILER-UNSUPPORTED` and `IRIS-LINEAGE-UNSUPPORTED`. A failure
is caught at the smallest scope first: one object, then one feature of it. A test fails the build on any error handler in
the package that neither re-raises nor records a warning.

Sampling follows the same rule. IRIS SQL has no random function, so a randomized row-count sample runs as plain
`TOP n` and says so, and a percentage sample below 100 skips the table's sampled metrics. Nothing is computed on a
substitute, and the connector does not emulate a random function.

## Consequences

- A least-privilege login ingests what it can read, and the status lists what it could not.
- Objects the login holds no privilege on are not listed by IRIS, so the connector cannot report them.
- A new kind of unsupported feature gets a prefix, a warning and a test, not a catch-all `except`.

## Amendment (v2, 2026-12-18)

A table whose profile query supplies the rows is not skipped for a percentage below 100, and no warning is recorded for
it. The base sampler reads the rows from the query and never applies the percentage, so the rule above applies only
when no profile query is set.
The record `ADR:2026-12-19-an-iris-profile-query-wins-over-a-percentage-sample` states this rule on its own.

## Amendment (v3, 2026-12-19)

The connector reads no query log for IRIS, so query-log lineage is not supported. With
`processQueryLineage` on and no `queryLogFilePath`, the lineage source records one `IRIS-LINEAGE-UNSUPPORTED` warning per
run and yields no query lineage; view lineage is unaffected, and a log file is still read.

## Amendment (v4, 2026-12-19)

The sampler refuses a table from its constructor, which runs while the profiler step creates the runner, outside the
step's own error handling, so the framework recorded each refusal as a failure. The profiler step now asks the sampler
class, through `ProfilerSource.is_skippable_sampling_error` (the hook the sample-data step already uses), whether the
error is a skip: if so it records one warning for the table and no failure; any other error is still a failure. A
percentage below 100 over many tables no longer fails the run's success threshold.

## Amendment (v5, 2026-12-23)

The data-quality step builds the same sampler while it creates the table's test-suite runner, also outside its own error
handling, so a table the sampler refuses was recorded as a failure there too. The step now asks the sampler class,
through `BaseTestSuiteRunner.is_skippable_sampling_error`: a skip is one warning for the table, no failure and no test
result, so the table's test cases keep their previous results. Any other error is still a failure.
