# CLI E2E v2 runs fail on any warning unless the suite says otherwise

- **Status:** Accepted
- **Revisions:** v1 2026-12-19 (initial)
- **Deciders:** Ingestion (OpenMetadata)
- **Guard:** `meta/test_cli.py`
- **Related:** open-metadata/openmetadata-collate#5961, #40274, #40893

## Context
Every `logger.warning` logged during a step counts in the run summary (`StatusWarningHandler`), so
a warning is how the connectors report a swallowed failure: a view without SQL, a data model that
could not be read, table DDL that could not be reflected. The v1 suites asserted zero warnings and
caught #40274 (PowerBI refresh history) and #40893 (table DDL) the night they merged. The v2 runner
checked exit code, success and errors only, so every v2 suite stayed green through both.

## Decision
1. `CliRunner.run` expects zero warnings by default. A run that is known to warn passes the exact
   count (`expected_warnings=N`) with a comment saying which warning and why it is expected.
2. A suite opts out (`expected_warnings=None`) only when warnings come from content it does not own
   and cannot be told apart, because the status file holds a count, not the warnings. Tableau is
   the one case: its site is shared and the Metadata API backfill warns for other content.

## Consequences
A connector change that starts logging a warning on an owned fixture turns that suite red, even
when ingestion succeeds; the fix is in the connector (a real failure, or a log level that should
be info) or an exact, commented count in the suite, never a blanket opt-out.
