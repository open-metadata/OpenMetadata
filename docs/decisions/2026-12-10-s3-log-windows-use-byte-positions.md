# S3 log windows use byte positions

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** Ingestion maintainers
- **Guard:** `S3LogStorageTest` and `IngestionLogTailerTest`

## Context

The forward log API starts at the beginning of a log and reports S3 object size for a completed run. Readers that need the newest lines would have to walk the object to find their line offsets.

## Decision

S3 log windows use exclusive byte positions and return complete lines in file order. A window that reads backward scans S3 ranges from the requested end. Windows include only persisted bytes so a cursor can resume on another server. A partial log that reopens after its archive has closed has a separate sequence of positions.

Each partial flush appends to the S3 object version it read. On a store that applies write preconditions atomically, the losing server keeps its batch queued for a flush against the newer version. Both object puts and multipart completion use [S3 conditional writes](https://docs.aws.amazon.com/AmazonS3/latest/userguide/conditional-writes.html).

The first write to a partial sets the `log-generation` user metadata to a UUID. Later appends preserve it. A partial is reopened if its modification time is newer than the archive or if their times match and their generation metadata differs. A reopened cursor uses a name-based UUID of that metadata. An older partial without the metadata uses its ETag, so replacement expires its cursor.

Runner uploads queue a partial flush as soon as the server accepts the batch. The upload handler waits up to two seconds for the queued flush. If that wait expires or the flush fails, the server owns the pending batch and keeps the existing retry path. Pipeline uploads use their usual size and timer thresholds.

A Server-Sent Events viewer can start with a window that ends at a byte position. The tailer sends that window first and filters shared live pages to bytes beyond the viewer's position. The window can carry `before` for older history. The window and each subsequent log page carry `after` for resuming at the end of their content.

The runner stream accepts `tail=N` on its first connection. Reconnects use `after`. The two parameters are mutually exclusive. If a resume position falls outside the live reader's replay range, the server starts a separate reader at that position, shared by resumes from the same cursor.

## Consequences

Consumers can open at the newest persisted lines and page backward without a line count. A window reads newly written lines after their next S3 flush. Each consumer scopes opaque cursors to its log and defines how to restart when the cursor expires. The existing forward log API keeps its line cursor and response shape.

S3Proxy 4.1.1 does not apply ETag preconditions atomically under concurrent writes. Use a store with atomic conditional writes when testing concurrent append correctness.
