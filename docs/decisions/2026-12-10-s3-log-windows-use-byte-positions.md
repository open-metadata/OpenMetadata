# S3 log windows use byte positions

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** Ingestion maintainers
- **Guard:** `S3LogStorageTest` and `IngestionLogTailerTest`

## Context

The forward log API starts at the beginning of a log and reports S3 object size for a completed run. Readers that need the newest lines would have to walk the object to find their line offsets.

## Decision

S3 log windows use exclusive byte positions and return complete lines in file order. A window that reads backward scans S3 ranges from the requested end. Pending local UTF-8 bytes use the same positions before and after a flush. A partial log that reopens after its archive has closed has a separate sequence of positions.

A Server-Sent Events viewer can start with a window that ends at a byte position. The tailer sends that window first and filters shared live pages to bytes beyond the viewer's position. The first event can carry `before` for older history. Events carry `after` for resuming at the end of their content.

## Consequences

Consumers can open at the newest lines and page backward without a line count. Each consumer scopes opaque cursors to its log and defines how to restart when the cursor expires. The existing forward log API keeps its line cursor and response shape.
