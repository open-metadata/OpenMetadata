# Retire RDF inference execution and rule administration in 2.1

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** Pere Miquel Brull
- **Guard:** RetiredRdfInferenceAppMigrationIT and RdfInferenceMaterializationIT#retiredRuleRoutesReturn404
- **Related:** ADR:2026-10-11-asserted-only-rdf-reads-name-every-non-inferred-graph

## Context

The app is installed and scheduled by default even when materialized inference is off. These
runs report completion with zero rules processed.

## Decision

Remove the scheduled app and its marketplace entry from the 2.1.2 seeds. The native 2.1.2
migration removes the persisted Quartz jobs and app entries before startup in OpenMetadata
and Collate. This covers the shipped entries and custom registrations of the retired class.
Retire the `/v1/rdf/rules` API, including list, get, upsert, delete, validate, and materialize.
Remove its SDK and UI clients, the rule runner, and the bundled rule definitions.

## Consequences

The upgrade preserves stored rule records, inferred facts, and historical run records. The
Ontology Explorer uses the stored records to explain existing inferred facts. Those facts reflect
the last materialization and can become stale as the source graph changes. Rebuilding the RDF
store from scratch clears the saved graphs.
