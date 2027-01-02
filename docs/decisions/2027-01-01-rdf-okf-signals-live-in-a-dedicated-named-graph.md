# OKF data-profile and structural signals live in a dedicated named graph and require full-table verification for exhaustiveness and uniqueness

- **Status:** Accepted
- **Revisions:** v1 2027-01-01 (initial)
- **Deciders:** OpenMetadata RDF and AI maintainers
- **Guard:** `RdfOkfSignalProjectorTest`, `RdfOkfSignalsLifecycleTest`, `RdfOntologyContractTest`, `RdfOntologyDescriptionContractTest`
- **Related:** ADR:2026-11-18-the-rdf-graph-carries-the-latest-quality-evidence, ADR:2026-12-01-rdf-sparql-reads-enforce-policy-ast-pushdown-on-fuseki, ADR:2026-12-20-undeclared-foreign-key-cardinality-is-inferred-from-unique-keys

## Context

Downstream SQL-generation and semantic-retrieval agents query Apache Jena Fuseki for compact,
bounded data-shape signals (top categorical values, value exhaustiveness, literal missing-value
sentinels, delimited multi-value columns, division-by-zero risk, non-positive measure anomalies,
dual-grain entity duplication, temporal bounds, documented enum drift, and paired display columns)
alongside catalog metadata in `https://open-metadata.org/graph/knowledge`.

Writing these derived OKF (Ontology Knowledge Fabric) signals directly into `graph/knowledge`
created two operational failures:

1. Scheduled and on-demand `RdfIndexApp` rebuilds replace `graph/knowledge` (and on blue-green
   rebuilds switch serving to a freshly seeded alternate dataset), wiping any signals written only
   to the previous serving dataset unless explicitly preserved and re-projected.
2. Asserting `om:isExhaustiveValues true` or `om:isUnique true` from sampled table profiles
   (e.g., 5% percentage or fixed-row samples) produced false closed-world enum lists and false 1:1
   join cardinality assumptions, causing missed rows and wrong SQL joins. Similarly, flagging
   `om:nonPositiveAnomaly` below 1% prevalence or `om:dualGrainEntity` at high duplication ratios
   (`>= 2.0x`, such as SKU/printing catalogs) introduced noisy rewrites.

## Decision

1. **Dedicated named graph.** All OKF column- and table-level signals live in the named graph
   `<baseUri>graph/okf-signals` (default `https://open-metadata.org/graph/okf-signals`), using the
   same table URI (`<baseUri>entity/table/<tableId>`) and column URI
   (`RdfUtils.columnUri(baseUri, columnFqn)`) conventions as `graph/knowledge`, plus
   `om:fullyQualifiedName` on each table subject that emits OKF signals.
2. **Atomic per-table reconciliation without clobbering external enrichers.** `RdfOkfSignalProjector`
   reconciles one table in a single SPARQL UPDATE containing one WHERE-bearing `DELETE` scoped to
   the table, its column URI prefix, and the projector's owned predicate set, followed by
   `INSERT DATA`. External SQL-parity predicates declared in `openmetadata.ttl` (such as
   `om:derivedColumnDrift`, `om:fkParentCoverage`, or `om:isEffectiveDatedHistory`) survive
   catalog/profile refreshes, while deleting a table removes all of its triples from
   `graph/okf-signals`. Live table/profile/sampleData refreshes run fail-soft so OKF projection
   errors never degrade core catalog projection health.
3. **Preservation across `RdfIndexApp` rebuilds.** Blue-green rebuilds copy existing
   `graph/okf-signals` triples from the active serving dataset into the build dataset before
   re-indexing refreshes catalog-derived OKF signals, and in-place `recreateIndex=true` rebuilds
   snapshot and restore `graph/okf-signals` around the maintenance clear.
4. **Full-table verification gate for exhaustiveness and uniqueness.** `om:isExhaustiveValues true`
   and `om:isUnique true` in `graph/okf-signals` are emitted ONLY when the latest `TableProfile`
   is unsampled (`profileSampleType != ROWS` and `profileSample == null || profileSample >= 100.0`;
   note that the `TableProfile` schema defaults `profileSampleType` to `PERCENTAGE` when
   `profileSample` is unset). Sampled profiles may still emit `om:profileTopValues`, but always
   with `om:isExhaustiveValues false`, and never assert `om:isUnique true`.
5. **Tightened anomaly and dual-grain thresholds.**
   - `om:nonPositiveAnomaly` requires at least `1.0%` non-positive prevalence (`1.0%..10.0%` with
     `>= 90%` positive values for general positive measures; `1.0%..60.0%` with `>= 40%` positive
     values for physical positive measures).
   - `om:dualGrainEntity` requires an unsampled profile, `rowCount >= 15`, a unique row key, and a
     repeated natural entity label strictly inside `1.01 < rowCount / distinctNaturalKey < 2.0`.
6. **RBAC and PII parity.** Because `graph/okf-signals` is a non-inferred, non-staging graph using
   the exact entity and column URIs of `graph/knowledge`, `AssertedOnlyQueries` includes it in
   asserted reads (both `/v1/rdf/sparql` with `GRAPH <https://open-metadata.org/graph/okf-signals>`
   and `/v1/rdf/agent/sparql` over the union default graph), and Fuseki Policy AST pushdown
   enforces the same entity-level RBAC rules. Sample data and column profiles are PII-masked via
   `PIIMasker` before OKF signal extraction so `PII.Sensitive` columns never emit value signals.

## Consequences

- Agents and SPARQL consumers can query `graph/okf-signals` directly (or via the asserted union
  default graph) without losing signals across scheduled `RdfIndexApp` rebuilds.
- Sampled table profiles never produce false closed-world enum assertions or false uniqueness
  claims; deployments needing exhaustive enums or verified uniqueness must run unsampled profiling
  or an external full-table enricher.
- Changing any OKF predicate name, datatype, named graph URI, or threshold requires updating
  `openmetadata.ttl`, `RdfOkfSignalProjector`, this record, and downstream consumers such as
  `JenaOntologyContext`.
