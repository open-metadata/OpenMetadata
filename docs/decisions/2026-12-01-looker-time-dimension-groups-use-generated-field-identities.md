# Looker time groups use generated field names for columns and lineage

- **Status:** Accepted
- **Revisions:** v1 2026-12-01 (initial) · v2 2026-12-21 (lineage matches field names only; typed references; untyped groups are time groups) · v3 2026-12-23 (declared fields keep their names)
- **Deciders:** Looker connector contributors (open-metadata/OpenMetadata#39496)
- **Guard:** `ingestion/tests/unit/topology/dashboard/test_looker_column_lineage.py`,
  `ingestion/tests/unit/topology/dashboard/test_looker_measures.py`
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

## Amendment (v2, 2026-12-21)

Generated timeframe names made a label collision reachable: a dimension `created` labelled
`created_date` was matched before the generated `created_date`, because column matching accepted a
label or a name and took the first column that fit. That misrouted both the warehouse → view edge and
the view → Explore edge.

- Looker matches lineage columns by field name only, never by label. LookML lineage targets are
  always field names, so a label match can only pick the wrong column. The shared
  `DashboardServiceSource._get_data_model_column_fqn` is unchanged for other connectors.
- A typed reference `${field::date}` resolves to `field`, the same as `${field}`, for both view
  column lineage and measure references.
- A dimension group without `type` is expanded as a time group, subject to the `extends` rule below.
  Looker's reference lists `time`, `duration` and `custom_calendar` without stating a default; the
  other two cannot work without their own parameters, so `time` is the only valid reading. A
  refinement that omits `type` keeps its base group's.
- In a view that `extends` another, a time or untyped group that does not state its own `timeframes`
  and `sql` may inherit them (and its type), and the connector does not resolve `extends`, so the group
  is skipped rather than guessed. `timeframes: []` counts as stated: it selects Looker's defaults.

## Amendment (v3, 2026-12-23)

A generated field can still share a name with another field: a `yesno` timeframe takes the bare group
name, and a dimension or measure can be called `<group>_<timeframe>`. Two columns with one name get the
whole view data model rejected.

- A generated field whose name a dimension, a measure or an earlier generated field already has is
  skipped, with a debug log. The field declared in LookML keeps its column and its lineage.
