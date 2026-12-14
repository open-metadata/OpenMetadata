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
vector-enabled create with HTTP 400 and the error type is `illegal_argument_exception`,
`mapper_parsing_exception` or `settings_exception`, retry once from the original mapping without
vector enrichment to preserve ordinary search. Any other failure, such as `resource_already_exists_exception`,
a permission error or a server error, is not retried. A template stored by the fallback keeps the
fingerprint of the mapping it intended and carries `_meta.vector_settings: rejected`. Startup
therefore does not rewrite every template on a cluster that cannot take the settings. The cost is
that a restart does not replace those templates after compatible k-NN support is installed; the
Search Indexing application rewrites templates and does.

Before registering the embedding handler, inspect managed targets in batches of 12 names to keep
request lines short. Add missing fields to k-NN-enabled concrete indexes individually so a conflict
on one cannot block the others. Repeat during Semantic Search validation, when a staged index is
registered and before promotion. Stop at the first transport failure and report the remaining
targets as not inspected, so an unresponsive cluster cannot hold startup for one timeout per index.
Log one combined error at initialization and continue startup. Never delete or swap an index
during repair, even if a document count suggests it is empty.

The staged-registration check runs right after the staged index was built from the same client, so
in practice it reports an index the fallback created plain. Only the promotion-time check can add a
missing field, and only when the promoting node has a client, the creating node did not, and no
vector was written in between. Promotion continues when a check reports a problem.

A write racing inspection can still establish a float mapping. An index auto-created from a template
carries the setting but not the field, and nothing reconciles it until a restart or a validation
run, so a vector written first maps as float. Validation reports mapping problems first and checks
provider output only when the mappings need nothing. "Compatible" means field type and dimension;
method, engine and space type are not compared. It cannot detect a same-dimension model change or
backfill old documents. See the [upgrade note](../opensearch-embedding-upgrade.md).
