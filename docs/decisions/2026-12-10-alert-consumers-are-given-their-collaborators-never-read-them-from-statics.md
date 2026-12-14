# Alert consumers are given their collaborators by the server that builds them, never read from statics

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** Adrià Manero
- **Guard:** `AlertConsumerFactoriesTest`, `AlertLedgerTest`, `AlertReconcilerTest`, `ReconcilerMetricsTest`, `TargetPacingTest`, `WebhookRequestsTest`, `AlertLogConsumerPacingTest`, `AuditLogWriterTest`
- **Related:** ADR:2026-12-09-change-event-consumers-run-on-their-own-runtime, ADR:2026-12-09-alert-targets-are-paced-per-channel-type

## Context

Alerting kept per-process state in statics: the send outcome handed from a publisher to the
dispatch in a thread-local, an interest cache keyed by alert version, the reconciler's series on
the global meter registry, a wall clock read for parking and a `Thread.sleep` for Retry-After, and
the alert's rows reached through `Entity` and the whole alert data access object. Consumers another
distribution adds are built by `ServiceLoader` with no arguments, so a distribution kept the client
its consumer needed in a static holder that the server filled at startup. Each of those could only be
tested by writing process-wide state, and a test that forgot to clear it leaked into the next.

## Decision

- **A service-loaded consumer gets the server through its factory.** `AlertConsumerFactory.on`
  takes a `ServerContext` (the server's `Jdbi` and configuration) and answers the factory as that
  server runs it; the server asks once, when it builds its alert consumers. A consumer source that
  needs the server is registered as a `ConsumerSourceFactory`, which the runtime asks once at
  start. A factory that needs nothing is itself. The registry of ids, aliases and kinds stays
  static: it holds no state of any server.
- **An alert's rows go through `AlertStore`**, a port of what the ledger writes and the reconciler
  reads. `JdbiAlertStore` runs the alert data access object's statements and adds none; tests use
  `InMemoryAlertStore`, whose writes through a turn's transaction apply only when the commit does.
- **A failed send carries what it learned.** A publisher whose send failed after the target
  answered throws `SendFailed` with the status the failure left and the target's `Refusal`; nothing
  is handed over on the thread.
- **A consumer owns its interest**, worked out once when it is built; an edit builds it again.
- **Time and waiting are passed in where they are used:** the reconciler's `MeterRegistry` and
  clock, the alert consumers' `Clock` in `AlertParts`, and the dispatch's `Sleeper` in its pacing.
  Production passes the global registry, the system clock and the thread's sleep from its own
  wiring; no default exists that only a test changes.
- **The audit log's actor lookup is a `BotUsers`** given to `AuditLogRepository` with the audit
  data access object it uses, rather than the whole collection of them.

## Consequences

- A unit test of a consumer, the ledger, the reconciler or the dispatch writes no static and waits
  on no clock. A static that production still requires is written by a test only under the interim
  rule, reset after it, on one thread, with the issue that removes it named.
- A distribution's consumer no longer needs a holder filled at startup: it builds what it needs
  from its own configuration when the server gives it the context.
- A distribution that registered a `ConsumerSource` directly still works; one that needs the server
  registers a `ConsumerSourceFactory` instead.
- To revisit: a consumer that needs a part of the server the context does not carry adds it to
  `ServerContext`, never a static of its own.
