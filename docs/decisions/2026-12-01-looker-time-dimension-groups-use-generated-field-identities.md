# Looker time groups use generated field names for columns and lineage

- **Status:** Accepted
- **Revisions:** v1 2026-12-01 (initial)
- **Deciders:** Looker connector contributors (open-metadata/OpenMetadata#39496)
- **Guard:** `ingestion/tests/unit/topology/dashboard/test_looker_column_lineage.py`
- **Related:** open-metadata/OpenMetadata#39495,
  ADR:2026-11-27-looker-view-column-lineage-reaches-the-fields-reading-each-column

## Context

Ingesting a time group under its bare name can collide with a valid ordinary dimension,
causing the view data model to be rejected and its lineage skipped.

## Decision

- Expand each distinct selected timeframe to `<group>_<timeframe>`, with normalized LookML type
  `date_<timeframe>`. The `yesno` exception uses `<group>` and type `yesno`.
- Omitted or empty `timeframes` use the 18
  [documented Looker defaults](https://cloud.google.com/looker/docs/reference/param-field-dimension-group#timeframes).
- Column creation and lineage share these normalized field identities.
- Non-time groups remain one bare-named column. Ordinary dimensions and measures are unchanged.

## Consequences

Reingestion changes column FQNs for previously synthetic time-group columns. No annotation migration
is provided; annotation retention across those changes has not been validated through live ingestion.
