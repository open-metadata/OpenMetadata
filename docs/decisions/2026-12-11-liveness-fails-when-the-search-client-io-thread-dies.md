# Liveness fails when the search client's I/O thread dies

- **Status:** Accepted
- **Revisions:** v1 2026-12-11 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `OpenMetadataServerHealthCheckTest`, `IoThreadWatcherTest`
- **Related:** none

## Context

The liveness probe (`/healthcheck` on the admin port, and `GET /api/v1/system/health`, which the
Helm charts probe) returned healthy unconditionally. It deliberately never checks the database or
the search cluster, because a probe tied to downstream latency restarts pods that a restart cannot
help and feeds a restart loop.

The Elasticsearch and OpenSearch clients run their HTTP I/O on a small set of threads that the
client never replaces. If one dies, for example from an `OutOfMemoryError`, requests on connections
held by the other threads still work at first. The first new connection assigned to the dead thread
then shuts the whole client down, healthy threads included, and every search fails with "I/O reactor
has been shut down" while the rest of the server keeps working. Nothing noticed, and only a restart
recovers it. Rebuilding the client in place is not an option: its managers and some repositories
hold it in `final` fields.

The client's own status (`getStatus()`, `Rest5Client.isRunning()`) is a later signal: it stays active
after the thread dies and changes only once a new connection reaches that thread.

## Decision

- Each search client builds its HTTP I/O threads through `IoThreadWatcher`, which records when one
  of them ends by throwing. A thread that ends normally, on close, is not recorded.
- `SearchClient.hasDeadIoThread()` reports it. It reads memory only and never recovers.
- `OpenMetadataServerHealthCheck` is unhealthy while it is true, and `GET /api/v1/system/health`
  returns 503 with the same message. Both endpoints share that one check.
- The probe still never asks the search cluster, the database or the cache anything over the
  network. Cluster reachability stays with `DatabseAndSearchServiceStatusJob` and its
  `omd_service_unreachable` counter, which feed alerts, not restarts.
- The background job poller, its heartbeat and the search index retry workers catch `Throwable`
  in their loops, so an `Error` cannot end them; nothing would restart them either.

## Consequences

- A server whose search client has lost an I/O thread is restarted by Kubernetes instead of
  serving failed searches until someone restarts it by hand. While the cause persists (the heap
  keeps running out), the pod can restart more than once; pod-restart alerts are what surface
  that.
- A readiness probe pointed at the same check (the OpenMetadata Helm chart does this) fails too, so
  the pod stops receiving any traffic, API and UI included and not only search, until the restarted
  server is ready.
- Exiting the JVM on any `OutOfMemoryError` (`-XX:+ExitOnOutOfMemoryError`) stays off: most such
  errors fail one request and leave the server healthy, and restarting on each of them caused
  repeated restarts when it was tried.
- Only failures this check can see are covered. Other long-lived threads (the Quartz schedulers,
  scheduled maintenance tasks) are not watched, and deployments without a liveness probe get the
  log line only.
- Revisit if a client can rebuild its transport safely, or if another in-process component shows
  the same failure: dead, while the server still reports healthy.
