# A secret id is logged only when it is a server-made path

- **Status:** Superseded by ADR:2026-11-19-an-unreadable-secret-reference-stops-ingestion
- **Revisions:** v1 2026-12-15 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `test_only_a_server_made_reference_is_shown`, `TestSecretReferenceLogging`, `test_a_credential_typed_as_a_reference_does_not_reach_the_logs`
- **Related:** #40026, #40673

## Context

With an external secrets manager the server hands ingestion `secret:<id>` references instead of
credentials. A user can type the credential itself after `secret:`. Ingestion and the secrets
managers logged the whole id when they read it and when the read failed, so that credential ended
up in the run log: a private key reached a run log this way.

## Decision

In a log line or an error message the id is shown only when it has the shape the server gives it:
`/<part>/<part>/<part>...`, three or more parts of `[A-Za-z0-9_.-]`, at most 512 characters
(`loggable_reference` in `metadata/utils/secrets/secrets_manager.py`). Anything else reads
`[hidden]`. For a hidden id the manager's error keeps only its type and any HTTP status or AWS
error code (`describe_error`), and its traceback is left out (`scrub_for_reference`): either can
repeat the id in forms no replace would catch, such as percent-encoded in a URL.

This holds for `CustomSecretStr`, the Kafka config resolver and the AWS, SSM, Azure Key Vault and
Kubernetes managers. On 2.1 only the log lines change: a failed read is still logged and the run
carries on.

## Consequences

Azure Key Vault, GCP and Kubernetes ids are joined with `-` or `_` rather than `/`, so they always
read as hidden. The shape check is not proof: a credential typed as three or more `/` parts of
those characters is still shown. If the server changes how it names secrets, this shape has to
change with it, or every real id is hidden from the logs.
