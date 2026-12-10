# S3 log windows use byte positions

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** Ingestion maintainers
- **Guard:** `S3LogStorageTest` and `IngestionLogTailerTest`

## Context

The forward log API starts at the beginning of a log and reports S3 object size for a completed run. Readers that need the newest lines would have to walk the object to find their line offsets.

## Decision

S3 log windows use exclusive byte positions and return complete lines in file order. A window that reads backward scans S3 ranges from the requested end. Windows include only persisted bytes so a cursor can resume on another server. A partial log that reopens after its archive has closed has a separate sequence of positions.

Each partial flush appends to the S3 object version it read. If another server publishes first, the losing server keeps its batch queued for a flush against the newer version. Both object puts and multipart completion use [S3 conditional writes](https://docs.aws.amazon.com/AmazonS3/latest/userguide/conditional-writes.html).

A Server-Sent Events viewer can start with a window that ends at a byte position. The tailer sends that window first and filters shared live pages to bytes beyond the viewer's position. The window can carry `before` for older history. The window and each subsequent log page carry `after` for resuming at the end of their content.

## Consequences

Consumers can open at the newest persisted lines and page backward without a line count. A window reads newly written lines after their next S3 flush. Each consumer scopes opaque cursors to its log and defines how to restart when the cursor expires. The existing forward log API keeps its line cursor and response shape.
