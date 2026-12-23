# Apache Solr is cataloged as SearchServiceType `Solr`, one SearchIndex per collection, over HTTP only

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial) · v2 2026-12-09 (listing follows the mode Solr reports; no fallback to cores on SolrCloud)
- **Deciders:** @myacoub91
- **Guard:** `ingestion/tests/unit/ingestion/source/search/solr/test_solr.py` and `ingestion/tests/unit/ingestion/source/search/solr/test_client.py` (mapping and HTTP-only discovery); the `searchServiceType` enum in `openmetadata-spec/.../searchService.json` (the contract)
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

## Amendment: listing follows the mode Solr reports

The v1 decision listed collections through the Collections API and fell back to the Cores API on any
error. On SolrCloud the Cores API returns shard replicas (for example `books_shard1_replica_n1`), and
only those hosted on the node asked, so a permission error or a transient failure ingested replicas
as indexes and soft-deleted the real collections.

Listing now follows the `mode` Solr reports in `admin/info/system`:

- `solrcloud`: collections come from the Collections API (`CLUSTERSTATUS` during ingestion, `LIST` in
  Test Connection). A listing error fails the run; it never falls back to the Cores API.
- `std` (standalone): every core is a user-facing index, listed through the Cores API.

The connector still needs no mode setting from the user and no ZooKeeper client.

