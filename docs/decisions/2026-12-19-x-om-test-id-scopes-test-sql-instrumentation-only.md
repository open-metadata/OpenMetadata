# X-OM-Test-Id scopes test SQL instrumentation only

- **Status:** Accepted
- **Revisions:** v1 2026-12-19 (initial)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `MetricsRequestFilterTest`, `HeaderProviderTest`, `TestRequestScopeTest`, `SqlQueryCounterTest`, `SqlFailureProbeTest`
- **Related:** #41136, #41138

## Context

Java integration tests that count SQL statements (`SqlQueryCounter`) or inject SQL failures
(`SqlFailureProbe`) previously required `@Isolated` because the server shares one `Jdbi` instance
across all concurrent HTTP worker threads. Without request-level attribution, SQL statements from
sibling test classes were counted or injected indiscriminately, serializing ~20 minutes of
integration tests.

Correlating outbound test requests with server-side SQL execution requires a contract shared
between `openmetadata-sdk`, `openmetadata-service`, and `openmetadata-integration-tests`, plus a
filter-ordering invariant that is not obvious from any single file.

## Decision

- The server reads the optional `X-OM-Test-Id` header (`RequestLatencyContext.CORRELATION_ID_HEADER`)
  in `MetricsRequestFilter` before `JwtFilter` (`@Priority(Priorities.AUTHENTICATION - 1)`), stores
  it on `RequestLatencyContext.RequestContext`, propagates it across async and bulk worker threads
  via `RequestLatencyContext.wrapWithContext(...)`, and clears it in
  `RequestLatencyContext.endRequest()`; it scopes test SQL instrumentation only and carries no
  authorization meaning.
- `openmetadata-sdk` attaches dynamic per-request headers through
  `OpenMetadataConfig.Builder#headerProvider(Supplier<Map<String, String>>)` evaluated when building
  each HTTP request in `OpenMetadataHttpClient`; values do not persist across requests.
- `openmetadata-integration-tests` binds a re-entrant, reference-counted thread-local correlation ID
  per test thread in `TestRequestScope`. `SqlQueryCounter.forRequests` and
  `SqlFailureProbe.forRequests` open a `TestRequestScope` and match only statements executing while
  `RequestLatencyContext.getContext()` carries that scope's ID, closing the scope if construction
  fails.

## Consequences

- `MetricsRequestFilter` must remain ordered before `JwtFilter` (`Priorities.AUTHENTICATION - 1`)
  so database queries performed during authentication and authorization are attributed to the same
  `RequestContext` and correlation ID.
- Server code must never use `X-OM-Test-Id` for authentication, authorization, tenancy, caching, or
  business logic; an absent or arbitrary header value has no effect on production behavior.
- Every code path that spawns worker threads while serving a request and expects SQL
  instrumentation to follow must wrap tasks with `RequestLatencyContext.wrapWithContext(...)`, which
  restores/clears the thread-local context on worker exit.
- Revisit only if request correlation moves to a standard distributed tracing header (such as W3C
  `traceparent`) already propagated across all SDK and server boundaries.
