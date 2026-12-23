# A LookML `Tier.<name>` tag sets the asset's Tier, and a different Tier already stored in OpenMetadata wins

- **Status:** Accepted
- **Revisions:** v1 2026-12-14 (initial)
- **Deciders:** ulixius9
- **Guard:** the tests selected by `pytest -k tier` in `ingestion/tests/unit/ingestion/source/dashboard/looker/test_looker.py` and `test_looker_metric_stage.py`
- **Related:** [Issue #40127](https://github.com/open-metadata/OpenMetadata/issues/40127)

## Context

Users want to declare Tier in Looker, as they can in dbt (`meta.openmetadata.tier`). LookML has no
place for custom metadata: Looker's validator rejects an unknown parameter such as `tier:`, and the
Looker API returns only parameters it knows. The free-text `tags:` list on explores, views and
measures is the only carrier. Dashboards and Looks have no tags at all.

Tier is a mutually exclusive classification. A bot PUT without `overrideMetadata` merges the sent
tags with the stored ones, so sending a Tier that differs from the stored one makes the server
reject the whole entity with a 400 on every run. Data models are written through the bulk API,
which honours `overrideMetadata` and then replaces tags within the classifications it sends.
Metrics are written by a single PUT, which never carries `overrideMetadata`.

## Decision

- A LookML tag that starts with `Tier.` (case-sensitive) on an explore, view or measure sets the
  asset's Tier to the existing tag of that name in the `Tier` classification. It is never created,
  and never under `LookerTags`. A Tier missing in OpenMetadata is dropped with a warning. When an
  asset has several, the first is used. Every other tag stays in `LookerTags`.
- Before sending a Tier, the connector reads the stored asset (including a soft-deleted one) the
  way the server checks it: Derived labels (inherited from the service) are ignored, and the Tier
  of each glossary term on the asset is read from the term, since the server derives term tags
  whatever glossary propagation is set to.
  - A glossary term carrying a different Tier always wins: the LookML Tier is skipped.
  - The asset's own different Tier wins too, except on a data model with `overrideMetadata`, where
    the bulk write replaces it. Metrics are written by a single PUT that merges regardless.
  - If the read fails, only the Tier is skipped. Every skip is logged.
- All of it applies only when `includeTags` is on.

## Consequences

A Tier a steward sets in OpenMetadata survives re-ingestion. Changing the Tier in LookML after it was
ingested only lands with `overrideMetadata` (data models) or after removing it in OpenMetadata
(Metrics). Each write of an asset with a LookML Tier costs one extra GET, plus one per glossary term
on it; a view joined into several explores is written, and read, once per explore. A deployment that
ingested a `Tier.<name>` tag before this change keeps the old `LookerTags."Tier.<name>"` label and
tag until an admin deletes them. A server rule that keeps the stored exclusive tag on a bot PUT
would remove the reads and fix the same case for dbt, but changes behaviour for every connector.
