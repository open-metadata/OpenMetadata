# A failed test connection step raises with its own error, capped at 1000 characters

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** Vishnu Jain
- **Guard:** `ingestion/tests/unit/ingestion/connections/test_test_connections.py` (`test_failed_mandatory_step_raises_with_its_error`, `test_failed_mandatory_step_error_is_capped`)
- **Related:** #40800, #40801, open-metadata/openmetadata-collate#9756

## Context

When a mandatory test connection step failed, `raise_test_connection_exception` raised only
`Failed to run the test connection step: <step name>` and dropped the step's `errorLog`. The run's
stored failure then said which step failed but not why, so a bad host, bad credentials and a
missing permission all looked the same. Collate's pipeline failure classifier reads the stored
failure text inside the cluster and sends only a fixed reason out, so it could not classify these
runs.

## Decision

- When a mandatory step fails, `SourceConnectionException` carries
  `Failed to run the test connection step: <step name>: <step errorLog>`. With no `errorLog`, the
  message stays `Failed to run the test connection step: <step name>`.
- The step error in that message is cut to its first 1000 characters
  (`MAX_TEST_CONNECTION_ERROR_LENGTH`): the driver's first lines hold the cause, and a full driver
  error can be long.

## Consequences

- Collate's classifier depends on this format. Rewording the message or dropping the step error
  sends those failures back to `unclassified` without any test in OpenMetadata failing.
- The same text was already written to the ingestion log, so nothing new is exposed.
