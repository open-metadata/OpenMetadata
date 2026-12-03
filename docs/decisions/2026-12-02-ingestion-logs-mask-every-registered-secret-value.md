# Ingestion masks every secret value it holds or resolves in every log record

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `tests/unit/models/test_secret_masker.py`, `test_ingest_debug_logs_the_parsed_config_with_its_secrets_masked_before_building_the_workflow` in `tests/unit/utils/test_logger.py`
- **Related:** ADR:2026-11-19-an-unreadable-secret-reference-stops-ingestion

## Context

Ingestion hid credentials in its logs by key name: `REDACTED_KEYS` replaced the
`serviceConnection` and `securityConfig` blocks in the CLI's config debug line, and nothing
else. A value printed anywhere else, such as a driver's error message, a formatted traceback or
a connection URL, was written as it was. The schema already says which fields are secret:
each one is a `CustomSecretStr`.

## Decision

- **What registers.** `_CustomSecretStr` registers its value with `secret_masker.register_secret`
  when it is built (a workflow file, an API response, an unpickled model) and when its value is
  read. A `secret:` reference registers the value it resolves to, through
  `resolve_secret_reference`, never the reference text.
- **Connection options and arguments are not secrets.** `resolve_option` resolves only a `secret:`
  reference among them, so `sslmode=require` or `http_scheme=https` never registers. The one
  exception is PyMySQL's `ssl_key_password`, which is a password and registers.
- **Where masking happens.** The first registration installs a log record factory that wraps the
  previous one. Every record created afterwards, by any logger, is masked before any handler or
  filter sees it: the formatted message, the exception text and the stack text. A filter on each
  handler was not enough, because Airflow, the CLI and the container entrypoints add and replace
  handlers after startup, and a logger with `propagate=False` never reaches the root handlers.
- **Records with a value in them.** The message replaces `msg` and `args` is cleared. A masked
  traceback goes to `exc_text` and `exc_info` is dropped, so a handler that formats the exception
  object itself prints nothing rather than the value. Records with no value keep their shape.
- **Short values.** Values under 5 characters are not masked, as in Airflow's
  `min_length_masked_secret`: masking every `abc` or `1234` would hide far more than the secret.
- **Spellings.** Each value is also masked URL-encoded (`quote`, `quote` with no safe characters,
  `quote_plus`, the way connection URLs carry it) and escaped as in JSON or a Python repr (a
  private key's newlines). Base64 is not: it is applied to a `user:password` pair, which cannot be
  derived from the value alone.
- **Cap.** At most 1,000 values; past that the value registered or read longest ago is dropped.
  Reading a secret registers it again, so a value the process keeps using is never the one
  dropped. The pattern is compiled at the next record after new values register, so a burst of
  registrations compiles once.
- **The CLI config line.** The CLI parses the config, logs the parsed model with every secret
  field serialized as the mask whatever its length, and only then builds the workflow. Building
  it resets the log level `--debug` set and may fail, and the line must show in both cases.
  The values of every free-form map in the parsed model, a dict-typed field (`connectionArguments`,
  Trino `proxies`) or the extra keys of a model (Kafka `consumerConfig`), are shown as the mask
  with their keys kept. The schema cannot classify them, users put credentials there, and they
  register only when a connection is built, after this line. The rule follows the model's shape,
  not key names, so a new free-form map is covered. `REDACTED_KEYS` and `redacted_config` are
  gone.
- **Fail closed.** Masking never makes a log call raise: an argument that cannot be printed is
  shown as `<unprintable Type>`, and a record that masking fails on is withheld, its text replaced
  by a fixed message.

## Consequences

A runner's logs hold no value of a field the schema marks as secret, whichever logger or handler
writes them, including tracebacks. A value in a field the schema does not mark as secret, such as
`connectionArguments`, is not masked; making it a secret is a schema change. Masking is
process-wide, so a common word used as a password is masked everywhere in that run; unit tests
start each test with no registered values for that reason. Once a value is registered, each
record costs one extra message format and one regex scan, about half a microsecond.
Anything that replaces the log record factory without calling the previous one turns masking
off; it would need to wrap it instead.
