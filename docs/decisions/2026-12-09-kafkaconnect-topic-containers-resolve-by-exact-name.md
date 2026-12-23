# A Kafka Connect dataset resolved from one topic finds its container by exact name, never by prefix

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** ShelRoman
- **Guard:** `TestS3SinkLineage` in `ingestion/tests/unit/ingestion/source/pipeline/kafkaconnect/test_kafkaconnect_s3_sink.py`
- **Related:** https://github.com/open-metadata/OpenMetadata/issues/40191

## Context

Confluent's storage sinks write each topic under `<topics.dir>/<topic>/`. The KafkaConnect source
resolved one container from `topics.dir` for the whole connector and linked every topic to it.
When that container was not in the catalog, a `<topics.dir>*` prefix search returned whichever
per-topic container came first, so every topic was linked to one topic's container. A prefix
search per topic fails the same way one level down: `orders*` finds `orders_eu`.

## Decision

A sink dataset that carries a `source_topic` is linked to that topic only. Today the S3 sink
resolver (`S3SinkConnector` configured with `s3.bucket.name`, and Confluent Cloud's `S3_SINK`)
produces these datasets.

Its container is looked up by exact bucket and path, both quoted as the server stores them: first
the topic's own path, then each parent directory of that path, deepest first. Each lookup runs in
every storage service named in `storageServiceNames`; with none named, it searches all storage
services for that exact bucket and path, as the source does for every container. No prefix or
wildcard search on the path is made, and the bucket is not a fallback. When nothing matches, the
topic gets a `Missing container` lineage result and no edge.

A dataset without a `source_topic`, from any other sink including the GCS and Azure Blob sinks,
keeps the exact-then-prefix lookup.

## Consequences

A catalog that models per-topic containers gets one edge per topic. One that models only
`topics.dir` links every topic to it. One that models neither gets no edge instead of a guessed
one. A topic whose path is not yet in the catalog, because nothing was flushed or the storage
ingestion filters it out, stays unresolved until the catalog has its container.

A container named by appending a suffix to the topic (`<topic>.v1`) is not found for a per-topic
dataset. Supporting that needs the storage connector's naming rule as an input, not a prefix
search. The GCS and Azure Blob sinks follow this record once they register a per-topic resolver.
