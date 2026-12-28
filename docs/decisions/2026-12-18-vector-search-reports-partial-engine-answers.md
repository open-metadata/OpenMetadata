# Vector search reports partial engine answers

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** Search and Context Health maintainers
- **Guard:** `OpenSearchVectorServiceTest`
- **Related:** ADR:2026-11-20-elasticsearch-and-opensearch-share-one-vector-index-service

## Context

Elasticsearch and OpenSearch can return hits alongside a timeout or failed shards.
A caller that saves its progress after such a search can miss hits.

## Decision

The vector search response includes `partial: true` if any page from the engine timed
out or reported failed shards. Complete responses omit `partial`.

## Consequences

Callers that advance state after a search decide how to handle a partial answer.
