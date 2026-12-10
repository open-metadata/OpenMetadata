# Retire the scheduled RDF inference app in 2.1

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** Pere Miquel Brull
- **Guard:** AppUpgradeMigrationIntegrationTest in Collate and review of the OpenMetadata app seeds
- **Related:** ADR:2026-10-11-asserted-only-rdf-reads-name-every-non-inferred-graph

## Context

The app is installed and scheduled by default even when materialized inference is off. These
runs report completion with zero rules processed.

## Decision

Remove the scheduled app and its marketplace entry from the 2.1.2 seeds. On upgrade, the native
and Collate migrations remove the persisted Quartz jobs and app entries before startup.
Administrators can still refresh the inference graphs by calling `POST /v1/rdf/rules/materialize`.

## Consequences

Installations that enabled the app's schedule move to explicit refreshes. The upgrade preserves
stored rules, derived facts, and historical run records.
