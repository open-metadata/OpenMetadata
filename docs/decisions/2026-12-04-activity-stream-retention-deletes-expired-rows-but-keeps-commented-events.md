# Activity stream retention deletes expired rows but keeps commented events

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** Ram Narayan Balaji
- **Guard:** `DataRetentionAppIT#test_activityStreamRetention_deletesExpiredEventsButKeepsCommentedOnes`
  (deletion rule, commented events kept, 0 keeps everything),
  `DataRetentionTest#activityStreamRetentionFallsBackToDefaultForConfigsSavedWithoutIt` (the default)
- **Related:** open-metadata/OpenMetadata#30333, open-metadata/OpenMetadata#30909

## Context

Nothing ever deleted `activity_stream` rows. The table is range-partitioned by month, but the 2.0
migration created only the catch-all partition (`p_max` on MySQL, `activity_stream_default` on
PostgreSQL), so every row lives there and dropping monthly partitions would remove nothing.
`ActivityStreamPartitionManager` was never scheduled, and wiring it as written is unsafe: on
PostgreSQL it detaches the default partition, so activity inserts fail until it is reattached; on
MySQL the first `REORGANIZE PARTITION p_max` copies the whole table with writes blocked.

Activity comments hang off their activity event (`conversation_entity.activityEventId`), and
Conversation V2 (#30909) decided they are kept forever unless an administrator sets
`activityCommentsRetentionPeriod`. The 2.0 migration also copied legacy feed rows into
`activity_stream` with their original timestamps.

## Decision

- Data Retention bounds `activity_stream` with batched row deletes, oldest first, in batches of
  `BATCH_SIZE` (10,000) through `idx_activity_timestamp`. Partition maintenance is not scheduled.
- `activityStreamRetentionPeriod` defaults to **90 days**, like `auditLogRetentionPeriod`; every
  Data Retention period except activity comments ships a non-zero default. A stored configuration
  without the field reads back as 90, so the first run after an upgrade deletes events older than
  that, including migrated legacy feed rows. **0 keeps every event forever.**
- An expired event that owns a comment thread (a `conversation_entity` row whose `activityEventId`
  is the event id) is skipped by this step. It goes on the first run after activity comment
  retention has removed its thread. A first reply posted to an expired event while a batch is
  deleting it can still create a thread for a deleted event: the reply path reads the event
  without a lock. The window is one batch on a weekly run, so it is accepted rather than locked.

## Consequences

- The table is bounded on every install without an administrator acting. An install that wants
  longer history sets a larger period or 0 before its first weekly run after the upgrade.
- Measured on 2M rows (1.5M expired): MySQL 8.4 drained in 106 s, PostgreSQL 15 in 42 s, both on
  index plans. MySQL showed insert latency up to 2.7 s while a batch committed.
- Revisit when someone measures the lock cost of splitting the catch-all partition on a
  production-sized table: monthly partitions with partition drops would then replace the row
  deletes for events without comments.
