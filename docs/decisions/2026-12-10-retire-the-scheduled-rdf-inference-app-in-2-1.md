# Retire scheduled and on-demand RDF inference runs in 2.1

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** Pere Miquel Brull
- **Guard:** RetiredRdfInferenceAppMigrationIT and RdfInferenceMaterializationIT#removedMaterializeRouteReturns405
- **Related:** ADR:2026-10-11-asserted-only-rdf-reads-name-every-non-inferred-graph

## Context

The app is installed and scheduled by default even when materialized inference is off. These
runs report completion with zero rules processed.

## Decision

Remove the scheduled app and its marketplace entry from the 2.1.2 seeds. The native 2.1.2
migration removes the persisted Quartz jobs and app entries before startup in OpenMetadata
and Collate.
Retire `POST /v1/rdf/rules/materialize` and its SDK and UI clients in the same release.
Deleting a custom rule clears its inference graph before soft-deleting the rule. The delete
endpoint returns HTTP `409` while another operation holds the inference lock, so clients can retry.

## Consequences

The upgrade preserves stored rules, derived facts, and historical run records. Existing inferred
graphs contain facts from the last successful run and can become stale as the source graph changes.
