# Messaging sample data counts decoded messages, up to a configured count, within a per-topic bound

- **Status:** Accepted
- **Revisions:** v1 2026-12-05 (initial)
- **Deciders:** ingestion
- **Guard:** `ingestion/tests/unit/source/messaging/test_sample_count.py`
- **Related:** ADR:2026-11-03-classification-model-outages-fail-after-sampling (auto-classification sampling, unchanged here)

## Context
The metadata workflow's sample data for topics had no count setting, and each source bounded it
differently. Kafka and Redpanda (`CommonBrokerSource`) made 10 poll attempts in a 10-second window,
so consumer errors, poll exceptions, tombstones and undecodable payloads each used up an attempt and
the sample came back short; tombstones were stored as the text `"None"`. Kinesis read one
`get_records` page with no `Limit` (up to 10,000 records) from the first shard that returned any.
NATS kept 10 messages from the newest 100 sequences. Pub/Sub does not sample. The auto-classification
pipeline already has a `sampleDataCount` (default 50) of its own, which its samplers honour.

## Decision
- `messagingServiceMetadataPipeline.json` gains `sampleDataCount`: default **10**, the sample every
  source took before, so existing pipelines keep their behaviour; minimum 1; maximum 1000, the same
  bounds as the auto-classification setting.
- Only a message that decodes counts towards it. Consumer errors, poll exceptions, tombstones and
  payloads that cannot be decoded are skipped and logged, not stored.
- Kafka/Redpanda keep a **10-second polling deadline per topic**. It bounds one topic, not the
  workflow, and is not configurable. Sampling also ends when a poll times out (no more messages)
  and after **3 consecutive poll exceptions**, so an unreachable broker does not spin for the whole
  window.
- Kinesis asks each `get_records` for the remaining count, moves on to further shards until the
  count is met, and follows at most **5 pages per shard**, stopping a shard once
  `MillisBehindLatest` is 0.
- NATS reads at most `max(100, 2 × count)` sequences per stream, keeping its 1 MB byte cap.
- Pub/Sub still does not sample; the setting's description says so, since one schema serves every
  messaging service.

## Consequences
- A configured count is an upper bound, not a promise: a sparse or empty topic, or the byte or page
  caps, return fewer messages, and the shortfall is logged.
- A larger count costs more time only up to the per-topic bounds above. Add a timeout setting only
  if a real topic needs more than 10 seconds to yield its sample.
- First-run sample persistence is out of scope.
