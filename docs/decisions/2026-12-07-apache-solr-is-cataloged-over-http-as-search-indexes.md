# Apache Solr is cataloged as SearchServiceType `Solr`, one SearchIndex per collection, over HTTP only

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial)
- **Deciders:** @myacoub91
- **Guard:** `ingestion/tests/unit/topology/search/test_solr.py` and `ingestion/tests/unit/source/search/solr/test_client.py` (mapping and HTTP-only discovery); the `searchServiceType` enum in `openmetadata-spec/.../searchService.json` (the contract)
- **Related:** #35625, PR #38949

## Context

OpenMetadata cataloged Elasticsearch, OpenSearch and CustomSearch as search services but
had no way to catalog Apache Solr. Adding Solr means adding a value to the `searchServiceType`
enum and a new `searchConnection` `oneOf` branch — a contract the server, the UI, ingestion
and downstream distributions all read — and deciding how a Solr deployment maps onto the
catalog's entities.

Solr runs in two modes: standalone (cores) and SolrCloud (collections, coordinated by
ZooKeeper). A SolrCloud-native client would talk to ZooKeeper via a new dependency (e.g.
kazoo); Solr also exposes everything needed over its HTTP admin APIs from any single node.

## Decision

Apache Solr is cataloged as `SearchServiceType` **`Solr`**. Each collection — or each core on
a standalone instance — becomes **one `SearchIndex`**, whose fields (including dynamic fields)
come from the Solr Schema API.

Discovery and extraction use **HTTP only, never ZooKeeper**: the Collections API
(`admin/collections?action=LIST`), falling back to the Cores API
(`admin/cores?action=STATUS`) when the Collections API is absent (standalone). The host may
point at any node of a SolrCloud cluster. The connector depends only on `requests`; no
ZooKeeper client is added.

## Consequences

- One connector serves both standalone and SolrCloud with no mode switch and no new
  dependency; it works against any reachable node.
- The connector sees only what the HTTP APIs expose. Topology that is only observable through
  ZooKeeper (shard/replica placement) is out of scope; revisiting it would mean adding a
  ZooKeeper client and superseding this record.
- The `Solr` enum value and connection schema are now a cross-component contract: removing or
  renaming either is a breaking change to stored services and must be migrated, not edited in
  place.
