# SparqlQueryExecutionGuard enforces runtime deadlines without per-principal or global concurrency caps

- **Status:** Accepted
- **Revisions:** v1 2026-12-27 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `SparqlQueryExecutionGuardTest`, `EntityNeighborhoodToolTest`, `FindByTagToolTest`
- **Related:** ADR:2026-09-16-agent-sparql-execution, ADR:2026-10-14-fuseki-image-of-record, PR #41781

## Context

`SparqlQueryExecutionGuard.shared()` previously enforced non-blocking hardcoded concurrency
semaphores (`GLOBAL_CONCURRENCY = 8`, `PRINCIPAL_CONCURRENCY = 2` across 64 hash stripes), as noted
in ADR:2026-09-16-agent-sparql-execution (Context and §A3).

Because `SparqlQueryExecutionGuard.shared()` backs `/api/v1/rdf/sparql`,
`/api/v1/rdf/sparql/agent`, and the RDF MCP tools (`sparql_query`, `entity_neighborhood`,
`find_by_tag`, `ontology_describe`), the 2-permit fail-fast per-principal cap caused immediate HTTP
`429 Too Many Requests` (`EXECUTION_CAPACITY_EXHAUSTED`) failures whenever a single user or AI
agent issued parallel metadata SPARQL reads (for example, fetching foreign-key edges, ontology
bindings, and OKF signals concurrently) or ran overlapping sessions under the same principal.
Read-only queries against Apache Jena Fuseki TDB2 are non-blocking MVCC reads over HTTP that
typically complete in ~15 ms, so rejecting the third concurrent read failed healthy workloads without
protecting a contended lock.

## Decision

- **No concurrency caps in `SparqlQueryExecutionGuard`.** `SparqlQueryExecutionGuard` does not
  enforce global or per-principal admission semaphores. Every query submitted to
  `SparqlQueryExecutionGuard.execute(principal, query)` runs on the shared virtual-thread executor
  (`sparql-user-query-*`) without fail-fast concurrency rejection.
- **Deadline and cancellation enforcement remain mandatory.** `SparqlQueryExecutionGuard` continues
  to enforce the outer runtime deadline (`SparqlQueryLimits.TIMEOUT_MILLIS`, 30 s), propagate
  caller cancellation and interruption to the worker thread via `future.cancel(true)`, and rethrow
  `Error` untouched.
- **Runaway-query protection relies on query bounds, timeouts, and remote Fuseki execution.**
  - `SparqlQueryLimits` enforces 100,000-character query length (`MAX_QUERY_CHARACTERS`), 1,000
    default / 10,000 maximum result rows (`DEFAULT_RESULT_LIMIT` / `MAX_RESULT_LIMIT`), 10 MiB
    output size (`MAX_OUTPUT_BYTES`), and the 30 s outer deadline (`TIMEOUT_MILLIS`).
  - `JenaFusekiStorage` executes SPARQL reads over HTTP (`QueryExecutionHTTP` /
    `RDFConnectionRemote` using JDK `HttpClient`), not in-process TDB iteration. Worker
    interruption aborts the in-flight HTTP call, and the `openmetadata/fuseki` server enforces its
    own server-side query timeout (`FUSEKI_QUERY_TIMEOUT_MS=50000`,
    ADR:2026-10-14-fuseki-image-of-record) and HTTP worker pool.
- **`QueryCapacityException` and `EXECUTION_CAPACITY_EXHAUSTED` stay intact.** Local ontology query
  execution (`OntologyReleaseQuery`, `OntologySparqlWorker`) still enforces its own capacity
  limits and throws `SparqlQueryExecutionGuard.QueryCapacityException`; REST and MCP error mappers
  (`AgentSparqlFailures`, `AgentSparqlTransport`, `RdfResource`, `GlossaryResource`,
  `OntologyResource`, MCP `DefaultToolContext`) retain their HTTP 429 mapping unchanged.

## Alternatives

- **Raise the hardcoded caps or block with a short acquire timeout.** Keeping JVM-local semaphores
  adds queueing latency and configuration surface for a bottleneck that does not exist on TDB2 MVCC
  reads, and per-pod caps cannot reflect shared Fuseki capacity across multi-replica deployments.

## Consequences

- Parallel SPARQL reads from the same principal or concurrent AI agent sessions succeed without
  spurious HTTP 429 rejections, while all guarded RDF REST and MCP surfaces keep the shared 30 s
  deadline and cancellation behavior.
- Amends ADR:2026-09-16-agent-sparql-execution where its Context and §A3 refer to the 8 global / 2
  per-principal caps; all other decisions in that record (authorization, query validation,
  readiness, completeness, output bounds, error codes) remain Accepted unchanged.
- Trade-off: an authenticated principal holding `ExecuteSparqlQuery` is no longer throttled by an
  in-process semaphore inside `SparqlQueryExecutionGuard`; burst traffic is bounded by
  OpenMetadata's HTTP server, `SparqlQueryLimits`, `TIMEOUT_MILLIS`, and Fuseki's own timeout and
  HTTP worker pool.
- Revisit if production telemetry shows concurrent SPARQL bursts from one principal saturating
  Fuseki or OpenMetadata response-buffering memory; in that case, introduce operator-configurable,
  queueing admission control or gateway-level rate limiting rather than hardcoded fail-fast caps.
