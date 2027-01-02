# Data contract search documents carry their governed entity's domains

- **Status:** Accepted
- **Revisions:** v1 2026-11-28 (initial); v2 2026-12-19 (domains come from the helper entity reads use); v3 2026-12-23 (every domain change, a domain delete included, reindexes the contracts from the database and is retried with its change)
- **Deciders:** Vamsi Krishna
- **Guard:** `DataContractIndexTest`, `DataContractDomainRefreshTest`, `DataContractSearchDomainAccessIT`, `DataContractSearchDomainMoveIT`
- **Related:** #39191, #38982, #39118, ADR:2026-11-03-search-applies-the-same-access-rules-as-entity-reads, ADR:2026-11-19-query-cost-documents-inherit-query-access-fields

## Context

`DataContract` does not have a `domains` field in its entity schema, so `SearchIndex.populateCommonFields` wrote `domains: []` into `data_contract_search_index`. Under search RBAC (`PolicyEnforcement.Surface.SEARCH` switched on through `/v1/rbac/preferences`, ADR:2026-12-04-rbac-preferences-hold-one-enforcement-toggle-per-surface), `RBACConditionEvaluator.hasDomain()` treats documents with no `domains.id` as domainless and visible to everyone, allowing users confined by `DomainOnlyAccessRole` to discover other domains' data contracts through `/v1/search/query`, `/v1/search/aggregate`, `/v1/search/export`, and other search endpoints.

Post-filtering search responses was rejected because it skews `hits.total`, breaks pagination, cannot protect aggregations or CSV exports, and leaves hidden hit counts observable.

## Decision

Populate top-level `domains` on `data_contract_search_index` documents from the governed entity's effective (direct or inherited) domains, in `DataContractIndex`. They come from `DataContractRepository.getGovernedEntityDomains`, the helper `ResourceContext.getDomains` uses for entity-read authorization, so search and entity reads take a contract's domains from one place. When the governed entity is gone or is not one a contract can govern, the contract is not indexed: a document without domains is one that every domain-only user can find.

Bulk writes read the governed entities of a batch together (`DataContractIndex.prefetchDomains`) and hand each document its domains in `DocBuildContext.prefetchedDomains`. A document built without them reads its governed entity in a `FreshReadScope`. The bulk sinks build documents on pooled threads, and `RequestEntityCache` keeps what earlier documents read on such a thread, so a plain read there can answer with the entity as it was before the change the document is written for, and put the old domain back without any failure to retry.

Keep the documents in step when domains change:

1. **Reindex from the database** the contracts of every entity whose domains changed and, when its type passes its domains down, of everything below it. This covers entity updates, `DataProduct` moves (`propagateInheritedDomainsToChildren`), CSV imports (`updateManyEntitiesForImport`) and domain deletes (`DomainRepository.preparePostDeleteCleanup`, from the assets that held the domain). The types that pass their domains down are those above one a contract can govern in `indexMapping.json`, so there is no second list to keep in step. Soft-deleted contracts are included; a soft delete does not flag their relationship to the entity.
2. **A deleted domain is not removed from the contract documents in place.** Its table can fall back to a domain it inherits, and the contract would be left with none.
3. **A renamed domain is rewritten in place**, so the contract index and its staged index are among the targets of the FQN rewrite (`updateAssetDomainFqnByPrefix`) and of the relabel (`referenceCopyTargets`).
4. **A refresh that fails is queued as the domain change it belongs to**, in the same kind of row as any other failed propagation. The retry worker by itself reindexes at most 5,000 entities below the one it retries, so without the change the contracts past them would keep the old domains; the replay pages through all of them. A replay that fails is left to the worker, which counts the attempt. Queueing itself would reset the attempts, and the retry would never end.

All language variants of `data_contract_index_mapping.json` already map `domains`, and `dataContract` has `parentAliases: []`, so indexing `domains` does not require a mapping change and does not surface data contracts under global `"all"` domain-asset listings.

## Consequences

A contract document costs a read of its governed entity. For a batch of contracts that is one read per governed type: the domains for 200 contracts take 44 SQL statements instead of 2,300, and reindexing the 200 takes 1.3 s instead of 3.5 s (MySQL and Elasticsearch of the integration tests, 2026-12-23). `DataProduct` moves and domain deletes do this inside the request that causes them.

Existing deployments have to run Search Indexing for `dataContract` once: documents written before this change have no domains until then, and stay visible to everyone. No index has to be recreated.
