# OpenSearch vector indexes keep embeddings in stored source

- **Status:** Accepted
- **Revisions:** v1 2026-10-21 (initial) · v2 2026-12-14 (entity mapping lifecycle)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `OpenSearchVectorReaderIT`, `OsUtilsTest`, `OpenSearchEmbeddingProvisioningTest` and `EmbeddingMappingInitializationIT`
- **Related:** [#35914](https://github.com/open-metadata/OpenMetadata/issues/35914), [k-NN#3138](https://github.com/opensearch-project/k-NN/pull/3138)

## Context

On OpenSearch 3.4.0, concurrent updates, merges and scroll cleanup can leave derived-source
vector readers closed. Subsequent embedding updates fail with `already_closed_exception`
even while the cluster is healthy. The regression test reproduced this for entity and chunk indexes.

## Decision

Create OpenSearch vector indexes with `index.knn.derived_source.enabled=false` and
`index.knn=true`. Entity mappings and both live and staged chunk mappings load these settings
from `openmetadata-spec/src/main/resources/elasticsearch/opensearch_vector_index_mapping.json`.
The resource is OpenSearch-specific; Elasticsearch mappings do not consume it.

## Consequences

Embedding generation, vector indexing and kNN queries remain enabled. Keeping vectors in
`_source` increases disk usage; the increase depends on the data and is not measured here.
The setting is static, so existing indexes need a full reindex that recreates the indexes.
Revisit the workaround when every supported OpenSearch version contains the upstream reader fix
and the regression passes with derived source enabled.

## Amendment v2 — Reserve entity settings before loading the provider

Server bootstrap and migration can create entity indexes before the embedding client exists
([#40586](https://github.com/open-metadata/OpenMetadata/issues/40586)). With Semantic Search enabled,
reserve the settings above on fingerprint-bearing entity indexes and templates. Only the initialized
client supplies a dimension because DJL measures its model at runtime. If OpenSearch rejects a
vector-enabled create with HTTP 400, retry once from the original mapping without vector enrichment
to preserve ordinary search. Fingerprint the actual template sent so the fallback can be replaced
after a plugin upgrade.

Before registering the embedding handler, inspect managed targets in batches of 12 names to keep
request lines short. Add missing fields to k-NN-enabled concrete indexes individually so a conflict
on one cannot block the others. Repeat on staged registration, before promotion and during Semantic
Search validation. Log one combined error at initialization and continue startup. Never delete or
swap an index during repair, even if a document count suggests it is empty.

A write racing inspection can still establish a float mapping. Validation checks mapping compatibility
and provider output. It cannot detect a same-dimension model change or backfill old documents.
See the [upgrade note](../opensearch-embedding-upgrade.md).
